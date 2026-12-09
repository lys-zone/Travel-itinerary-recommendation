<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  addItineraryDay,
  addItineraryItem,
  clearItineraryDay,
  deleteItinerary,
  deleteItineraryDay,
  deleteItineraryItem,
  moveItineraryItem,
  updateItineraryLodgingTime,
  updateItineraryTravelMode,
  fetchItineraryDetail,
  fetchItineraryPdf,
  fetchItineraryRelatedProducts,
  lockItineraryItem,
  orderItineraryDay,
  replaceItineraryItem,
  revokeItineraryShare,
  shareItinerary,
  fetchItineraryUndoHistory,
  undoItineraryEdit,
  updateItineraryItemStay,
} from '@/api/itinerary'
import { searchPois } from '@/api/poi'
import { adjustItinerary } from '@/api/assistant'
import ItineraryExplanation from '@/components/ItineraryExplanation.vue'
import ItineraryMap from '@/components/ItineraryMap.vue'
import ItineraryTimeline from '@/components/ItineraryTimeline.vue'
import ItineraryWeatherCard from '@/components/ItineraryWeatherCard.vue'
import { downloadBlob } from '@/utils/download'

const PACE_LABELS = { relaxed: '轻松', moderate: '适中', packed: '紧凑' }
const BUDGET_LABELS = { low: '经济', medium: '舒适', high: '品质' }
const COMPANION_LABELS = { solo: '独自出行', couple: '情侣同行', family: '家庭出游', friends: '朋友结伴' }
const LODGING_LABELS = { reuse: '优先不换酒店', cheap: '价格优先', auto: '算法权衡' }
const ALGO_LABELS = {
  'plan-alns-v1': 'ALNS 深度优化',
  'plan-greedy-v1': '贪心初始解',
}

const route = useRoute()
const router = useRouter()

const detail = ref(null)
const loading = ref(true)
const errorText = ref('')
const deleting = ref(false)
/** 当前分享状态：token 为空表示未分享 */
const share = reactive({ token: '', url: '', views: 0, expiresAt: '', loading: false })
/** 行程关联商品：按景点分组的门票与全站套餐，加载失败时静默隐藏 */
const tickets = reactive({ poiGroups: [], packages: [], loading: false })
/** 勾选的门票：skuId -> 数量 */
const picked = reactive({})
const pickedItems = computed(() => {
  const list = []
  for (const group of tickets.poiGroups) {
    for (const sku of group.skus) {
      if (picked[sku.skuId]) list.push({ ...sku, quantity: picked[sku.skuId] })
    }
  }
  return list
})
const pickedTotalCent = computed(() =>
  pickedItems.value.reduce((sum, item) => sum + item.priceCent * item.quantity, 0),
)

/** 后端时间可能带小数秒，统一裁掉再解析，兼容各浏览器 */
function parseExpireTime(value) {
  if (!value) return NaN
  return new Date(String(value).replace(/\.\d+$/, '')).getTime()
}

const shareExpired = computed(() => {
  if (!share.url || !share.expiresAt) return false
  return parseExpireTime(share.expiresAt) <= Date.now()
})

const shareExpireText = computed(() => {
  if (!share.expiresAt) return ''
  const date = new Date(parseExpireTime(share.expiresAt))
  if (Number.isNaN(date.getTime())) return ''
  const pad = (value) => String(value).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
})

/** 替换站点：弹窗内搜索候选，选中后调接口并就地刷新 */
const replaceState = reactive({
  visible: false,
  item: null,
  lodging: false,
  keyword: '',
  loading: false,
  results: [],
})
const replaceSaving = ref(false)
const lockSaving = ref(false)
/** 编辑模式：拖动排序、改停留、移除与添加点位，改动即时保存 */
const editing = ref(false)
const editSaving = ref(false)
/** 本次会话是否还有可撤销的手动编辑（后端快照 10 分钟有效） */
const undoAvailable = ref(false)
const undoCount = ref(0)
/** 撤销剩余有效秒数，用于倒计时提示 */
const undoSeconds = ref(0)
/** 撤销历史（最近 8 步），点某一步回退到该步之前 */
const undoHistory = ref([])
const undoHistoryVisible = ref(false)
const undoHistoryLoading = ref(false)
let undoHistorySeq = 0
/** 撤销条上显示最近一步做了什么，避免刷新后不知道会撤什么 */
const undoLatestLabel = computed(() => undoHistory.value[0]?.label || '')
let undoTimer = null
/** 费用变化时短暂高亮，避免用户错过金额变化 */
const costPulse = ref(false)
let costPulseTimer = null
watch(() => detail.value?.totalCost, (next, prev) => {
  if (next == null || prev == null || Number(next) === Number(prev)) return
  costPulse.value = false
  if (costPulseTimer) clearTimeout(costPulseTimer)
  nextTick(() => {
    costPulse.value = true
    costPulseTimer = setTimeout(() => {
      costPulse.value = false
    }, 1200)
  })
})
const addState = reactive({ visible: false, dayIndex: 1, afterItemId: null, keyword: '', loading: false, results: [] })
/** 加天弹窗：选择沿用/新酒店/不加住宿 */
const dayAddState = reactive({
  visible: false,
  afterDayIndex: null,
  lodgingMode: 'reuse',
  keyword: '',
  loading: false,
  results: [],
  hotel: null,
})
const pdfLoading = ref(false)
const explanationRef = ref(null)
const assistantText = ref('')
const assistantLoading = ref(false)
const assistantResult = ref(null)
const assistantError = ref('')
const adjustOpen = ref(false)
/** 多动作或待选序号时，逐条展示动作结果 */
const assistantOutcomes = computed(() => {
  const result = assistantResult.value
  if (!result || !Array.isArray(result.results)) return []
  return result.results.length > 1 || result.requiresChoice ? result.results : []
})

function openAdjust() {
  assistantError.value = ''
  assistantResult.value = null
  adjustOpen.value = true
}

/** 转到悬浮助手继续对话式调整，助手会自动带入当前行程 */
function openAssistant() {
  adjustOpen.value = false
  window.dispatchEvent(new CustomEvent('travel:assistant-open'))
}

const itineraryId = computed(() => Number(route.params.id))
const params = computed(() => detail.value?.params || {})
const isDraft = computed(() => detail.value?.status === 'draft')

function parseDate(value) {
  if (!value) return null
  const text = String(value)
  const date = new Date(text.length === 10 ? `${text}T00:00:00` : text)
  return Number.isNaN(date.getTime()) ? null : date
}

function formatDateTime(value) {
  const date = parseDate(value)
  if (!date) return '未记录'
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(
    date.getHours(),
  )}:${pad(date.getMinutes())}`
}

const money = (value) => `¥${Math.round(Number(value) || 0)}`
const distanceText = (meters) => {
  const value = Number(meters) || 0
  if (value <= 0) return '0 m'
  return value >= 1000 ? `${(value / 1000).toFixed(1)} km` : `${Math.round(value)} m`
}

const meta = computed(() => {
  const d = detail.value
  if (!d) return ''
  const parts = []
  if (d.startDate) parts.push(`${d.startDate} 起`)
  parts.push(`${d.dayCount} 天 ${d.nights} 晚`)
  if (d.pace) parts.push(PACE_LABELS[d.pace] || d.pace)
  if (d.budgetLevel) parts.push(`${BUDGET_LABELS[d.budgetLevel] || d.budgetLevel}预算`)
  if (d.companion) parts.push(COMPANION_LABELS[d.companion] || d.companion)
  return parts.join(' · ')
})

/** 「重新规划」带上本次行程的偏好；出发日期不回填，避免落在过去 */
const replanTarget = computed(() => {
  const d = detail.value
  if (!d) return { path: '/itinerary/plan' }
  const query = {
    days: d.dayCount ? String(d.dayCount) : '',
    pace: d.pace || '',
    budgetLevel: d.budgetLevel || '',
    companion: d.companion || '',
  }
  if (d.interests?.length) query.interests = d.interests.join(',')
  // 高级约束从参数快照回填（TD-69）；出发日期仍不带，避免旧日期已过去
  const p = d.params || {}
  if (Number(p.budgetAmount) > 0) query.budgetAmount = String(Math.round(Number(p.budgetAmount)))
  if (p.lodgingPreference && p.lodgingPreference !== 'auto') {
    query.lodgingPreference = p.lodgingPreference
  }
  const lodgingIds = Array.isArray(p.lodgingPoiIds) ? p.lodgingPoiIds : []
  if (lodgingIds.some(Boolean)) {
    query.lodging = lodgingIds.map((id) => (id ? String(id) : '')).join(',')
  } else if (p.lodgingPoiId) {
    query.lodging = String(p.lodgingPoiId)
  }
  // 必去点优先按天回填；行程内新增的必去点不在分组里，顺次补进有空位的天
  const maxDays = Number(p.days) > 0 ? Number(p.days) : 15
  const mustDays = Array.isArray(p.mustVisitByDay) ? p.mustVisitByDay : []
  const flatMust = Array.isArray(p.mustVisitIds) ? p.mustVisitIds : []
  if (mustDays.some((list) => Array.isArray(list) && list.length) || flatMust.length) {
    const seen = new Set()
    const groups = mustDays.slice(0, maxDays).map((list) => {
      const out = []
      for (const id of (Array.isArray(list) ? list : []).slice(0, 3)) {
        if (!seen.has(id)) {
          seen.add(id)
          out.push(id)
        }
      }
      return out
    })
    for (const id of flatMust) {
      if (seen.has(id)) continue
      seen.add(id)
      let target = groups.find((list) => list.length < 3)
      if (!target && groups.length < maxDays) {
        target = []
        groups.push(target)
      }
      if (target) target.push(id)
    }
    if (seen.size) {
      const trimmed = groups.slice()
      while (trimmed.length && !trimmed[trimmed.length - 1].length) trimmed.pop()
      query.mustVisit = trimmed.map((list) => list.join(',')).join('|')
    }
  }
  Object.keys(query).forEach((key) => {
    if (!query[key]) delete query[key]
  })
  return { path: '/itinerary/plan', query }
})

const interestText = computed(() => {
  const list = detail.value?.interests || []
  return list.length ? list.join('、') : '未设置（按默认画像）'
})

const dayWindow = computed(() => {
  const start = params.value.dayStart
  const end = params.value.dayEnd
  return start && end ? `${start} – ${end}` : '未记录'
})

const lodgingText = computed(
  () => LODGING_LABELS[params.value.lodgingPreference] || '未记录',
)

const algoText = computed(
  () => ALGO_LABELS[detail.value?.algoVersion] || detail.value?.algoVersion || '未记录',
)

async function load() {
  if (!Number.isInteger(itineraryId.value) || itineraryId.value <= 0) {
    loading.value = false
    errorText.value = '行程不存在或已删除'
    return
  }
  loading.value = true
  errorText.value = ''
  undoAvailable.value = false
  undoCount.value = 0
  share.token = ''
  share.url = ''
  share.views = 0
  tickets.poiGroups = []
  tickets.packages = []
  Object.keys(picked).forEach((key) => delete picked[key])
  try {
    const res = await fetchItineraryDetail(itineraryId.value)
    applyDetail(res.data)
    loadTickets()
    // 首页草稿「第二天太赶」这类按天调整：保存后带 adjust 参数跳来，落地后自动执行一次
    const adjustText = route.query.adjust
    if (typeof adjustText === 'string' && adjustText.trim()) {
      router.replace({ query: { ...route.query, adjust: undefined } })
      sendAdjustment(adjustText.trim())
    }
  } catch (error) {
    detail.value = null
    errorText.value =
      error.status === 404 ? '行程不存在或已删除' : error.message || '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

function applyDetail(data) {
  detail.value = data
  explanationRef.value?.reset()
  share.token = data.shareToken || ''
  share.url = data.shareUrl || ''
  share.views = data.shareViews || 0
  share.expiresAt = data.shareExpiresAt || ''
  undoCount.value = Number(data.undoCount) || 0
  undoAvailable.value = undoCount.value > 0
  undoSeconds.value = Number(data.undoExpiresIn) || 0
  if (!undoAvailable.value) {
    undoHistory.value = []
    undoHistoryVisible.value = false
  } else {
    loadUndoHistory()
  }
}

async function sendAdjustment(text, confirmed = false) {
  const content = (text || '').trim()
  // 二次确认的续发需要绕过 loading 拦截
  if (!content || (assistantLoading.value && !confirmed)) return
  assistantLoading.value = true
  assistantError.value = ''
  try {
    const res = await adjustItinerary(itineraryId.value, content, confirmed)
    assistantResult.value = res.data
    if (res.data.detail) applyDetail(res.data.detail)
    if (res.data.requiresConfirmation && !confirmed) {
      try {
        await ElMessageBox.confirm(res.data.message, '确认行程调整', {
          confirmButtonText: '确认',
          cancelButtonText: '取消',
          type: 'warning',
        })
      } catch {
        return
      }
      await sendAdjustment(content, true)
      return
    }
    if (res.data.action === 'REPLAN' && confirmed) {
      await router.push({ path: '/itinerary/plan', query: assistantPlanQuery(res.data.replanQuery || {}) })
      return
    }
    if (res.data.requiresChoice) return
    ElMessage.success(res.data.message)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      assistantError.value = error.message || '调整失败，请稍后重试'
    }
  } finally {
    assistantLoading.value = false
  }
}

function assistantPlanQuery(source) {
  const query = {}
  Object.entries(source).forEach(([key, value]) => {
    if (value == null || value === '') return
    if (key === 'interests' || key === 'preferredTags') {
      if (Array.isArray(value) && value.length) query[key] = value.join(',')
    } else if (key === 'mustVisitByDay') {
      if (Array.isArray(value) && value.length) query.mustVisit = value.map((day) => day.join(',')).join('|')
    } else if (key === 'mustVisitIds') {
      if (Array.isArray(value) && value.length) query.mustVisit = value.join(',')
    } else if (typeof value !== 'object') {
      query[key] = String(value)
    }
  })
  return query
}

/** 关联商品失败不影响行程主内容，只是不显示预订区块 */
async function loadTickets() {
  tickets.loading = true
  try {
    const res = await fetchItineraryRelatedProducts(itineraryId.value)
    tickets.poiGroups = res.data.poiGroups || []
    tickets.packages = res.data.packages || []
  } catch {
    tickets.poiGroups = []
    tickets.packages = []
  } finally {
    tickets.loading = false
  }
}

function toggleSku(sku) {
  if (picked[sku.skuId]) {
    delete picked[sku.skuId]
  } else {
    picked[sku.skuId] = 1
  }
}

/** 数量受库存与限购约束，减到 0 视为取消勾选 */
function stepSku(sku, delta) {
  const current = picked[sku.skuId] || 0
  const cap = Math.min(sku.stock || 99, sku.limitPerUser || 99)
  const next = current + delta
  if (next < 1) {
    delete picked[sku.skuId]
    return
  }
  if (next > cap) return
  picked[sku.skuId] = next
}

function goBatchConfirm() {
  if (!pickedItems.value.length) return
  const items = pickedItems.value
    .map((item) => `${item.productId}:${item.skuId}:${item.quantity}`)
    .join(',')
  router.push({ path: '/orders/confirm', query: { items } })
}

function openReplace(item) {
  replaceState.visible = true
  replaceState.item = item
  replaceState.lodging = item.itemType === 'lodging'
  replaceState.keyword = ''
  replaceState.results = []
  searchReplace()
}

/** 住宿模式只搜酒店，普通模式排除住宿，避免把白天站点换成酒店 */
async function searchReplace() {
  replaceState.loading = true
  try {
    const res = await searchPois({
      keyword: replaceState.keyword.trim() || undefined,
      size: 10,
    })
    const currentId = replaceState.item?.poiId
    replaceState.results = (res.data?.list || []).filter((poi) => {
      if (poi.id === currentId) return false
      const lodging = poi.categoryL1 === '住宿服务'
      return replaceState.lodging ? lodging : !lodging
    })
  } catch (error) {
    replaceState.results = []
    ElMessage.error(error.message || '搜索地点失败')
  } finally {
    replaceState.loading = false
  }
}

async function confirmReplace(poi) {
  if (!replaceState.item || replaceSaving.value) return
  replaceSaving.value = true
  try {
    const res = await replaceItineraryItem(
      itineraryId.value,
      replaceState.item.id,
      poi.id,
    )
    applyDetail(res.data)
    replaceState.visible = false
    ElMessage.success(`${replaceState.lodging ? '已换为' : '已替换为'}「${poi.name}」，可撤销`)
  } catch (error) {
    ElMessage.error(error.message || '替换失败')
  } finally {
    replaceSaving.value = false
  }
}

function toggleEditing() {
  editing.value = !editing.value
}

/** 末尾加一天：打开加天弹窗，可选沿用酒店、自选酒店或不加住宿 */
function openAddDay() {
  openDayDialog(null)
}

/** 第 offset 天（0 起）的日期文案，与时间线保持一致 */
function addDayText(startDate, offset) {
  if (!startDate) return '日期待定'
  const date = new Date(`${String(startDate).slice(0, 10)}T00:00:00`)
  if (Number.isNaN(date.getTime())) return '日期待定'
  date.setDate(date.getDate() + offset)
  return `${date.getMonth() + 1} 月 ${date.getDate()} 日`
}

/** 在指定天之后插入一天：打开加天弹窗 */
function openInsertDay(afterDayIndex) {
  openDayDialog(afterDayIndex)
}

function openDayDialog(afterDayIndex) {
  if (!detail.value || editSaving.value) return
  const nextDay = (detail.value.dayCount || 0) + 1
  if (nextDay > 15) {
    ElMessage.warning('行程最多支持 15 天')
    return
  }
  dayAddState.visible = true
  dayAddState.afterDayIndex = afterDayIndex
  dayAddState.lodgingMode = 'reuse'
  dayAddState.keyword = ''
  dayAddState.results = []
  dayAddState.hotel = null
}

async function searchHotel() {
  dayAddState.loading = true
  try {
    const res = await searchPois({
      keyword: dayAddState.keyword.trim() || undefined,
      size: 10,
    })
    dayAddState.results = (res.data?.list || []).filter(
      (poi) => poi.categoryL1 === '住宿服务',
    )
  } catch (error) {
    dayAddState.results = []
    ElMessage.error(error.message || '搜索酒店失败')
  } finally {
    dayAddState.loading = false
  }
}

function chooseHotel(poi) {
  dayAddState.hotel = poi
}

async function confirmDayAdd() {
  if (!detail.value || editSaving.value) return
  if (dayAddState.lodgingMode === 'pick' && !dayAddState.hotel) {
    ElMessage.warning('请先选择一家酒店')
    return
  }
  const withLodging = dayAddState.lodgingMode !== 'none'
  const after = dayAddState.afterDayIndex
  const lodgingPoiId = dayAddState.lodgingMode === 'pick' ? dayAddState.hotel.id : null
  editSaving.value = true
  try {
    const res = await addItineraryDay(itineraryId.value, withLodging, after, lodgingPoiId)
    applyDetail(res.data)
    dayAddState.visible = false
    const where = after == null ? '末尾' : `第 ${after} 天之后`
    const hotelTip = dayAddState.lodgingMode === 'pick' && dayAddState.hotel
      ? `（含一晚 ${dayAddState.hotel.name}）`
      : withLodging ? '（含一晚住宿）' : ''
    ElMessage.success(`已在${where}添加一天${hotelTip}`)
  } catch (error) {
    ElMessage.error(error.message || '添加失败，请稍后重试')
  } finally {
    editSaving.value = false
  }
}

/** 一键清空当天景点与餐饮，保留住宿和必去点 */
async function openClearDay(dayIndex) {
  if (!detail.value || editSaving.value) return
  const target = (detail.value.days || []).find((day) => day.dayIndex === dayIndex)
  if (!target) return
  const items = target.items || []
  const removable = items.filter((item) => item.itemType !== 'lodging' && !item.mustVisit)
  if (!removable.length) {
    ElMessage.warning('没有可清空的点位，必去点需先取消')
    return
  }
  try {
    await ElMessageBox.confirm(
      `将移除第 ${dayIndex} 天的 ${removable.length} 个景点/餐饮，必去点和住宿保留。`,
      '清空当天',
      { confirmButtonText: '清空', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  editSaving.value = true
  try {
    const res = await clearItineraryDay(itineraryId.value, dayIndex)
    applyDetail(res.data)
    ElMessage.success(`已清空第 ${dayIndex} 天的 ${removable.length} 个点位，可撤销`)
  } catch (error) {
    ElMessage.error(error.message || '清空失败，请稍后重试')
  } finally {
    editSaving.value = false
  }
}

/** 修改单段交通方式：后端估算时长费用并顺延当天时刻 */
async function handleTravelMode({ item, mode }) {
  if (!detail.value || editSaving.value) return
  const label = {
    walk: '步行',
    cycling: '骑行',
    driving: '打车',
    transit: '公交地铁',
    self_drive: '自驾',
  }[mode] || '新方式'
  editSaving.value = true
  try {
    const res = await updateItineraryTravelMode(itineraryId.value, item.id, mode)
    applyDetail(res.data)
    ElMessage.success(`这段已改为${label}，时刻已顺延，可撤销`)
  } catch (error) {
    ElMessage.error(error.message || '修改失败，请稍后重试')
  } finally {
    editSaving.value = false
  }
}

/** 跨天移动点位 */
async function openMove({ item, fromDay, toDay }) {
  if (!detail.value || editSaving.value) return
  const name = item.poiName || item.name || '该点位'
  try {
    await ElMessageBox.confirm(
      `将「${name}」从第 ${fromDay} 天移到第 ${toDay} 天。两天的时刻与费用会重新计算。`,
      '移动点位',
      { confirmButtonText: '移动', cancelButtonText: '取消', type: 'info' },
    )
  } catch {
    return
  }
  editSaving.value = true
  try {
    const res = await moveItineraryItem(itineraryId.value, item.id, toDay)
    applyDetail(res.data)
    ElMessage.success(`已移到第 ${toDay} 天，可撤销`)
  } catch (error) {
    ElMessage.error(error.message || '移动失败，请稍后重试')
  } finally {
    editSaving.value = false
  }
}

/** 删除某一天：空天直接删，有内容时连同当天点位一起删除 */
async function openRemoveDay(targetDayIndex) {
  if (!detail.value || editSaving.value) return
  const days = detail.value.days || []
  if (!days.length) return
  const lastDay = days[days.length - 1]
  const dayIndex = Number(targetDayIndex) || lastDay.dayIndex
  const target = days.find((day) => day.dayIndex === dayIndex) || lastDay
  if ((detail.value.dayCount || 0) <= 1) {
    ElMessage.warning('行程至少保留 1 天')
    return
  }
  const items = target.items || []
  const contentCount = items.filter((item) => item.itemType !== 'lodging').length
  const force = contentCount > 0
  const contentTip = force ? `，将连同当天 ${contentCount} 个点位` : ''
  const lodgingTip = items.some((item) => item.itemType === 'lodging') ? '，该天的住宿会一并移除' : ''
  try {
    await ElMessageBox.confirm(
      `将删除第 ${target.dayIndex} 天（${addDayText(detail.value.startDate, target.dayIndex - 1)}）${contentTip}${lodgingTip}，行程回到 ${target.dayIndex - 1} 天。`,
      '删除一天',
      { confirmButtonText: force ? '连同点位删除' : '删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  editSaving.value = true
  try {
    const res = await deleteItineraryDay(itineraryId.value, target.dayIndex, force)
    applyDetail(res.data)
    ElMessage.success(`已删除第 ${target.dayIndex} 天${force ? `（含 ${contentCount} 个点位）` : ''}`)
  } catch (error) {
    ElMessage.error(error.message || '删除失败，请稍后重试')
  } finally {
    editSaving.value = false
  }
}

/** 编辑模式下的改动都即时保存，接口返回最新详情后整体替换 */
async function saveEdit(task, successText) {
  if (editSaving.value) return
  editSaving.value = true
  try {
    const res = await task()
    applyDetail(res.data)
    if (successText) ElMessage.success(successText)
  } catch (error) {
    ElMessage.error(error.message || '保存失败，请稍后重试')
  } finally {
    editSaving.value = false
  }
}

async function undoLastEdit() {
  await undoSteps(1, '已撤销上一步修改')
}

/** 回退到某一步之前：index 为该步在历史里的序号（1=最新） */
async function undoToStep(step) {
  await undoSteps(step.index, `已回退到「${step.label}」之前`)
}

async function undoSteps(steps, successText) {
  if (editSaving.value) return
  editSaving.value = true
  try {
    const res = await undoItineraryEdit(itineraryId.value, steps)
    applyDetail(res.data)
    ElMessage.success(successText)
  } catch (error) {
    ElMessage.error(error.message || '撤销失败，请稍后重试')
  } finally {
    editSaving.value = false
  }
}

async function toggleUndoHistory() {
  if (undoHistoryVisible.value) {
    undoHistoryVisible.value = false
    return
  }
  undoHistoryVisible.value = true
  await loadUndoHistory()
}

async function loadUndoHistory() {
  const seq = ++undoHistorySeq
  undoHistoryLoading.value = true
  try {
    const res = await fetchItineraryUndoHistory(itineraryId.value)
    if (seq !== undoHistorySeq) return
    undoHistory.value = res.data?.steps || []
  } catch {
    if (seq === undoHistorySeq) undoHistory.value = []
  } finally {
    if (seq === undoHistorySeq) undoHistoryLoading.value = false
  }
}

function handleReorder({ dayIndex, itemIds }) {
  saveEdit(
    () => orderItineraryDay(itineraryId.value, dayIndex, itemIds),
    '顺序已更新，交通与费用已重算',
  )
}

async function handleRemove(item) {
  if (editSaving.value) return
  if (item.mustVisit) {
    try {
      await ElMessageBox.confirm('这是必去点，移除后会从必去列表中移出。', '移除必去点', {
        type: 'warning',
        confirmButtonText: '仍要移除',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  saveEdit(
    () => deleteItineraryItem(itineraryId.value, item.id),
    '已移除该站点并重算当天安排',
  )
}

function handleStay({ item, minutes }) {
  saveEdit(
    () => updateItineraryItemStay(itineraryId.value, item.id, minutes),
    '停留时长已更新，时刻已重算',
  )
}

function openAdd(dayIndex, afterItemId = null) {
  addState.visible = true
  addState.dayIndex = dayIndex
  addState.afterItemId = afterItemId
  addState.keyword = ''
  addState.results = []
  searchAdd()
}

/** 从某条之后添加 */
function handleAddAfter({ dayIndex, itemId }) {
  openAdd(dayIndex, itemId)
}

/** 调整住宿入住时间 */
function handleLodgingTime({ item, time }) {
  saveEdit(
    () => updateItineraryLodgingTime(itineraryId.value, item.id, time),
    '入住时间已更新',
  )
}

/** 添加点位：排除住宿类与当天已有点位，避免重复添加 */
async function searchAdd() {
  addState.loading = true
  try {
    const day = (detail.value?.days || []).find((row) => row.dayIndex === addState.dayIndex)
    const existing = new Set(
      (day?.items || []).map((row) => row.poiId).filter((id) => id != null),
    )
    const res = await searchPois({
      keyword: addState.keyword.trim() || undefined,
      size: 10,
    })
    addState.results = (res.data?.list || []).filter(
      (poi) => poi.categoryL1 !== '住宿服务' && !existing.has(poi.id),
    )
  } catch (error) {
    addState.results = []
    ElMessage.error(error.message || '搜索地点失败')
  } finally {
    addState.loading = false
  }
}

function confirmAdd(poi) {
  saveEdit(async () => {
    const res = await addItineraryItem(
      itineraryId.value,
      addState.dayIndex,
      poi.id,
      addState.afterItemId,
    )
    addState.visible = false
    ElMessage.success(`已添加「${poi.name}」`)
    return res
  }, '')
}

async function downloadPdf() {  if (!detail.value || pdfLoading.value) return
  pdfLoading.value = true
  try {
    const blob = await fetchItineraryPdf(itineraryId.value)
    downloadBlob(blob, `${detail.value.title || '行程'}.pdf`)
    ElMessage.success('PDF 已开始下载')
  } catch (error) {
    ElMessage.error(error.message || 'PDF 生成失败，请稍后重试')
  } finally {
    pdfLoading.value = false
  }
}

async function toggleLock(item) {
  if (lockSaving.value) return
  const next = !item.mustVisit
  lockSaving.value = true
  try {
    const res = await lockItineraryItem(itineraryId.value, item.id, next)
    applyDetail(res.data)
    ElMessage.success(next ? '已设为必去，可撤销' : '已取消必去，可撤销')
  } catch (error) {
    ElMessage.error(error.message || '操作失败')
  } finally {
    lockSaving.value = false
  }
}

function goBack() {
  // 有历史记录时后退，保留列表页码与滚动位置；直接从外部打开时回到列表
  if (window.history.state?.back) router.back()
  else router.push('/itinerary')
}

async function generateShare() {
  if (!detail.value || share.loading) return
  share.loading = true
  try {
    const res = await shareItinerary(detail.value.id)
    share.token = res.data.shareToken || ''
    share.url = res.data.shareUrl || ''
    share.expiresAt = res.data.shareExpiresAt || ''
    ElMessage.success('分享链接已生成')
  } catch (error) {
    ElMessage.error(error.message || '生成分享链接失败')
  } finally {
    share.loading = false
  }
}

async function copyShare() {
  if (!share.url) return
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(share.url)
    } else {
      // 非安全上下文（http 局域网）没有 clipboard API，退回隐藏 textarea
      const input = document.createElement('textarea')
      input.value = share.url
      input.style.position = 'fixed'
      input.style.opacity = '0'
      document.body.appendChild(input)
      input.select()
      document.execCommand('copy')
      document.body.removeChild(input)
    }
    ElMessage.success('链接已复制')
  } catch {
    ElMessage.warning('复制失败，请手动选择链接')
  }
}

async function revokeShare() {
  if (!detail.value || share.loading) return
  try {
    await ElMessageBox.confirm(
      '取消后旧链接会立即失效，确定取消分享吗？',
      '取消分享',
      {
        type: 'warning',
        confirmButtonText: '取消分享',
        cancelButtonText: '保留链接',
        confirmButtonClass: 'el-button--danger',
      },
    )
  } catch {
    return
  }
  share.loading = true
  try {
    await revokeItineraryShare(detail.value.id)
    share.token = ''
    share.url = ''
    share.views = 0
    share.expiresAt = ''
    ElMessage.success('已取消分享')
  } catch (error) {
    ElMessage.error(error.message || '取消分享失败')
  } finally {
    share.loading = false
  }
}

async function remove() {
  if (!detail.value || deleting.value) return
  try {
    await ElMessageBox.confirm(
      `删除「${detail.value.title}」后无法恢复，确定继续吗？`,
      '删除行程',
      {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      },
    )
  } catch {
    return
  }
  deleting.value = true
  try {
    await deleteItinerary(detail.value.id)
    ElMessage.success('行程已删除')
    router.replace('/itinerary')
  } catch (error) {
    if (error.status === 404) {
      ElMessage.info('该行程已不存在')
      router.replace('/itinerary')
    }
  } finally {
    deleting.value = false
  }
}

watch(() => route.params.id, load)
/** 助手在对话里调整了当前行程后，就地刷新数据，不必手动刷新页面 */
async function onItineraryUpdated(event) {
  if (Number(event?.detail?.id) !== itineraryId.value) return
  try {
    const res = await fetchItineraryDetail(itineraryId.value)
    applyDetail(res.data)
    ElMessage.success('行程已按你的要求调整')
  } catch {
    // 刷新失败保持当前内容，用户可手动重试
  }
}

onMounted(() => {
  load()
  window.addEventListener('travel:itinerary-updated', onItineraryUpdated)
  undoTimer = setInterval(() => {
    if (undoSeconds.value > 0) {
      undoSeconds.value -= 1
      if (undoSeconds.value === 0) undoAvailable.value = false
    }
  }, 1000)
})

onBeforeUnmount(() => {
  window.removeEventListener('travel:itinerary-updated', onItineraryUpdated)
  if (undoTimer) clearInterval(undoTimer)
  if (costPulseTimer) clearTimeout(costPulseTimer)
})
</script>

<template>
  <section class="page detail-page">
    <button class="back" type="button" @click="goBack">← 返回我的行程</button>

    <div v-if="loading" class="detail-shell">
      <div class="card skeleton-head" />
      <div class="card skeleton-day" />
      <div class="card skeleton-day" />
    </div>

    <div v-else-if="errorText" class="empty card">
      <p class="h3">{{ errorText }}</p>
      <p class="meta empty-hint">可以返回列表查看其他行程</p>
      <router-link to="/itinerary" class="btn btn--ghost">返回我的行程</router-link>
    </div>

    <div v-else-if="detail" class="detail-shell">
      <div class="card head">
        <div class="head-top">
          <span class="status" :class="{ 'status--warn': isDraft }">
            {{ isDraft ? '草稿 · 有约束未满足' : '已生成' }}
          </span>
          <div class="head-actions">
            <button class="btn btn--primary" type="button" @click="openAdjust">AI 调整</button>
            <button
              v-if="undoAvailable"
              class="btn btn--ghost"
              type="button"
              @click="toggleUndoHistory"
            >
              撤销历史
            </button>
            <button class="btn btn--ghost" type="button" @click="toggleEditing">
              {{ editing ? '完成编辑' : '编辑行程' }}
            </button>
            <router-link to="/products?type=PACKAGE" class="btn btn--ghost">预订行程套餐</router-link>
            <router-link :to="replanTarget" class="btn btn--ghost">重新规划</router-link>
            <button
              class="btn btn--danger"
              type="button"
              :disabled="deleting"
              @click="remove"
            >
              {{ deleting ? '删除中…' : '删除' }}
            </button>
          </div>
        </div>

        <h1 class="title head-title">{{ detail.title }}</h1>
        <p class="meta">{{ meta }}</p>
        <p class="meta num">
          生成于 {{ formatDateTime(detail.createdAt) }} · {{ algoText }}
        </p>

        <div class="stats">
          <div class="stat" :class="{ 'stat--pulse': costPulse }">
            <span class="stat-value num">{{ money(detail.totalCost) }}</span>
            <span class="meta">预估花费</span>
          </div>
          <div class="stat">
            <span class="stat-value num">{{ detail.totalTravelMinutes || 0 }} 分</span>
            <span class="meta">交通</span>
          </div>
          <div class="stat">
            <span class="stat-value num">{{ distanceText(detail.totalDistanceM) }}</span>
            <span class="meta">距离</span>
          </div>
          <div class="stat">
            <span class="stat-value num">{{ detail.dayCount }} 天</span>
            <span class="meta">时长</span>
          </div>
        </div>
      </div>

      <p v-if="isDraft" class="notice notice--warn">
        这份行程有硬约束未完全满足（例如预算超支或必去点排不下），建议调整参数后重新规划。
      </p>

      <!-- 编辑模式与非编辑模式都保留撤销入口，避免长页面里找不到 -->
      <div v-if="undoAvailable" class="undo-bar">
        <span>{{ undoLatestLabel ? `最近一步：${undoLatestLabel}` : '有可撤销的修改' }}（剩余 {{ Math.ceil(undoSeconds / 60) }} 分钟）</span>
        <div class="undo-bar-actions">
          <button type="button" :disabled="editSaving" @click="undoLastEdit">撤销上一步</button>
          <button type="button" :disabled="editSaving" @click="toggleUndoHistory">查看历史</button>
        </div>
      </div>

      <ItineraryWeatherCard :itinerary-id="itineraryId" :day-count="detail.dayCount || 0" />

      <div v-if="tickets.poiGroups.length || tickets.packages.length" class="card booking">
        <div class="booking-head">
          <p class="info-title">行程门票与套餐</p>
          <span class="meta">勾选行程中的门票，可一次下单</span>
        </div>
        <div v-for="group in tickets.poiGroups" :key="group.poiId" class="booking-group">
          <router-link :to="`/poi/${group.poiId}`" class="booking-poi">
            {{ group.poiName || '行程景点' }}
          </router-link>
          <div class="booking-skus">
            <div
              v-for="sku in group.skus"
              :key="sku.skuId"
              class="booking-sku"
              :class="{ 'booking-sku--on': picked[sku.skuId] }"
            >
              <label class="booking-pick">
                <input
                  type="checkbox"
                  :checked="Boolean(picked[sku.skuId])"
                  @change="toggleSku(sku)"
                />
                <span class="booking-sku-name">{{ sku.name }}</span>
                <span class="booking-sku-product meta">{{ sku.productTitle }}</span>
              </label>
              <div v-if="picked[sku.skuId]" class="booking-qty">
                <button type="button" aria-label="减少数量" @click="stepSku(sku, -1)">−</button>
                <span class="num">{{ picked[sku.skuId] }}</span>
                <button type="button" aria-label="增加数量" @click="stepSku(sku, 1)">+</button>
              </div>
              <span class="booking-sku-price num">{{ money(sku.priceCent / 100) }}</span>
            </div>
          </div>
        </div>
        <div v-if="pickedItems.length" class="booking-foot">
          <span class="meta">
            已选 {{ pickedItems.length }} 项 · 合计
            <b class="num booking-foot-total">{{ money(pickedTotalCent / 100) }}</b>
          </span>
          <button class="btn btn--primary" type="button" @click="goBatchConfirm">
            一起下单
          </button>
        </div>
        <div v-if="tickets.packages.length" class="booking-packages">
          <span class="meta">行程套餐</span>
          <router-link
            v-for="pkg in tickets.packages"
            :key="pkg.id"
            :to="`/products/${pkg.id}`"
            class="booking-package"
          >
            {{ pkg.title }} · {{ money(pkg.minPriceCent / 100) }} 起
          </router-link>
        </div>
      </div>

      <el-dialog
        v-model="adjustOpen"
        title="让助手调整这份行程"
        width="min(520px, 92vw)"
        append-to-body
      >
        <p class="meta assistant-dialog-sub">AI 助手 · 改动即时生效，10 分钟内可撤销</p>
        <div class="assistant-quick">
          <button type="button" :disabled="assistantLoading" @click="sendAdjustment('第一天太赶')">第一天太赶</button>
          <button type="button" :disabled="assistantLoading" @click="sendAdjustment('酒店换便宜点')">酒店换便宜点</button>
        </div>
        <form class="assistant-form" @submit.prevent="sendAdjustment(assistantText)">
          <input
            v-model="assistantText"
            maxlength="200"
            aria-label="行程调整指令"
            placeholder="如：第二天删掉两个点位、删掉所有餐饮、把西湖换成灵隐寺"
          />
          <button class="btn btn--primary" type="submit" :disabled="assistantLoading || !assistantText.trim()">
            {{ assistantLoading ? '处理中…' : '发送' }}
          </button>
        </form>
        <p v-if="assistantResult" class="assistant-result" role="status">{{ assistantResult.message }}</p>
        <ul v-if="assistantOutcomes.length" class="assistant-results">
          <li v-for="(outcome, index) in assistantOutcomes" :key="index">{{ outcome.message }}</li>
        </ul>
        <div v-if="assistantResult?.requiresChoice && assistantResult.candidates?.length" class="assistant-choices">
          <button
            v-for="choice in assistantResult.candidates"
            :key="choice.itemId || choice.poiId"
            type="button"
            :disabled="assistantLoading"
            @click="sendAdjustment(String(choice.index))"
          >
            {{ choice.index }}. {{ choice.label }}
          </button>
          <button
            v-if="assistantResult.hasMoreChoices"
            type="button"
            class="assistant-more"
            :disabled="assistantLoading"
            @click="sendAdjustment('换一批')"
          >
            换一批（共 {{ assistantResult.choiceTotal }} 个候选）
          </button>
        </div>
        <ul v-if="assistantResult?.warnings?.length" class="assistant-warnings">
          <li v-for="warning in assistantResult.warnings" :key="warning">{{ warning }}</li>
        </ul>
        <div v-if="assistantResult?.applied" class="assistant-undo">
          <span>{{ undoAvailable ? `改动已生效，可撤销（剩余 ${Math.ceil(undoSeconds / 60)} 分钟）` : '本次修改已完成' }}</span>
          <button v-if="undoAvailable" type="button" :disabled="assistantLoading" @click="undoLastEdit">撤销</button>
        </div>
        <p v-if="assistantError" class="assistant-error" role="alert">{{ assistantError }}</p>
        <p class="meta assistant-hint">支持按名称或「第二个/最后一个」定位，也能删除、替换、必去、加点、改停留/交通/入住、加删天与跨天移动；地点同名时会列出候选。</p>
        <button type="button" class="assistant-dialog-link" @click="openAssistant">想要对话式修改？打开助手</button>
      </el-dialog>

      <ItineraryExplanation ref="explanationRef" :itinerary-id="itineraryId" />

      <div v-if="detail.premium || detail.guideContent" class="card guide">
        <div class="booking-head">
          <p class="info-title">深度攻略</p>
          <span class="meta">{{ detail.locked ? '购买后解锁' : '已解锁' }}</span>
        </div>
        <template v-if="detail.locked">
          <div class="guide-mask" aria-hidden="true">
            <span>逐日路线与时间安排</span>
            <span>门票预约与入园提示</span>
            <span>本地人避坑与时令玩法</span>
          </div>
          <div class="guide-lock">
            <p class="meta">购买「深度行程解锁」后即可查看完整攻略。</p>
            <router-link
              v-if="detail.guideUnlockProductId"
              :to="`/products/${detail.guideUnlockProductId}`"
              class="btn btn--primary"
            >
              解锁深度攻略
            </router-link>
            <span v-else class="meta">暂无可购买的解锁商品</span>
          </div>
        </template>
        <pre v-else class="guide-content">{{ detail.guideContent || '这份行程暂无深度攻略内容。' }}</pre>
      </div>

      <div class="card share-card">
        <div class="share-head">
          <p class="info-title">分享行程</p>
          <span
            v-if="share.url"
            class="share-state"
            :class="{ 'share-state--expired': shareExpired }"
          >
            {{ shareExpired ? '已过期' : `已开启 · ${share.views} 次查看` }}
          </span>
        </div>

        <template v-if="share.url && !shareExpired">
          <div class="share-link">
            <input
              class="share-input"
              :value="share.url"
              readonly
              aria-label="分享链接"
              @focus="$event.target.select()"
            />
            <button class="btn btn--ghost" type="button" @click="copyShare">复制链接</button>
          </div>
          <p v-if="shareExpireText" class="share-expire meta">
            有效期至 {{ shareExpireText }}，到期后自动失效
          </p>
          <div class="share-actions">
            <a :href="share.url" target="_blank" rel="noopener" class="text-link">打开分享页</a>
            <button
              class="text-danger"
              type="button"
              :disabled="share.loading"
              @click="revokeShare"
            >
              {{ share.loading ? '处理中…' : '取消分享' }}
            </button>
          </div>
        </template>

        <template v-else-if="share.url">
          <p class="meta share-hint">
            链接已于 {{ shareExpireText }} 过期。重新生成会换一个新链接，旧链接保持失效。
          </p>
          <button
            class="btn btn--ghost share-create"
            type="button"
            :disabled="share.loading"
            @click="generateShare"
          >
            {{ share.loading ? '生成中…' : '重新生成分享链接' }}
          </button>
          <div class="share-actions">
            <button
              class="text-danger"
              type="button"
              :disabled="share.loading"
              @click="revokeShare"
            >
              {{ share.loading ? '处理中…' : '取消分享' }}
            </button>
          </div>
        </template>

        <template v-else>
          <p class="meta share-hint">
            生成链接后，任何人可匿名查看这份行程；画像与生成参数不会暴露。
          </p>
          <button
            class="btn btn--ghost share-create"
            type="button"
            :disabled="share.loading"
            @click="generateShare"
          >
            {{ share.loading ? '生成中…' : '生成分享链接' }}
          </button>
        </template>

        <div class="share-pdf">
          <button
            class="btn btn--ghost share-pdf-btn"
            type="button"
            :disabled="pdfLoading"
            @click="downloadPdf"
          >
            {{ pdfLoading ? '生成中…' : '下载 PDF' }}
          </button>
          <span class="meta">A4 行程单，可直接转发</span>
        </div>
      </div>

      <div class="card info">
        <p class="info-title">生成参数</p>
        <div class="info-row">
          <span class="info-label">兴趣类别</span>
          <span class="info-value">{{ interestText }}</span>
        </div>
        <div class="info-row">
          <span class="info-label">每日时间</span>
          <span class="info-value num">{{ dayWindow }}</span>
        </div>
        <div class="info-row">
          <span class="info-label">每日上限</span>
          <span class="info-value num">
            {{ params.maxPois ? `${params.maxPois} 个点` : '未记录' }}
          </span>
        </div>
        <div class="info-row">
          <span class="info-label">住宿偏好</span>
          <span class="info-value">{{ lodgingText }}</span>
        </div>
        <div v-if="detail.budgetAmount" class="info-row">
          <span class="info-label">总预算</span>
          <span class="info-value num">{{ money(detail.budgetAmount) }}</span>
        </div>
        <div v-if="params.mustVisitIds?.length" class="info-row">
          <span class="info-label">必去点</span>
          <span class="info-value num">{{ params.mustVisitIds.length }} 个</span>
        </div>
        <div v-if="params.lodgingPoiIds?.filter(Boolean).length" class="info-row">
          <span class="info-label">指定酒店</span>
          <span class="info-value num">
            {{ params.lodgingPoiIds.filter(Boolean).length }} 晚
          </span>
        </div>
        <div v-else-if="params.lodgingPoiId" class="info-row">
          <span class="info-label">指定酒店</span>
          <span class="info-value">已指定</span>
        </div>
      </div>

      <ItineraryMap :days="detail.days" />

      <div v-if="editing" class="edit-hint">
        <span>
          编辑模式：拖动或用 ↑↓ 调整顺序，可改停留、替换、必去与移除，改动即时保存并重算交通与费用，可撤销最近 8 步。
          <em v-if="undoAvailable" class="undo-remain">撤销剩余 {{ Math.ceil(undoSeconds / 60) }} 分钟</em>
        </span>
        <button
          v-if="undoAvailable"
          type="button"
          class="edit-undo"
          :disabled="editSaving"
          :title="`还可撤销 ${undoCount} 步，剩余 ${Math.ceil(undoSeconds / 60)} 分钟`"
          @click="undoLastEdit"
        >
          撤销上一步
        </button>
        <button
          v-if="undoAvailable"
          type="button"
          class="edit-undo edit-undo-history"
          :class="{ active: undoHistoryVisible }"
          :disabled="editSaving"
          :title="`查看最近 ${undoCount} 步撤销历史`"
          @click="toggleUndoHistory"
        >
          撤销历史
        </button>
      </div>

      <div v-if="undoHistoryVisible" class="undo-history">
        <p class="undo-history-title">
          撤销历史（点某一步回退到该步之前）
          <span v-if="undoHistoryLoading" class="undo-history-loading">加载中…</span>
        </p>
        <div v-if="undoHistory.length" class="undo-history-list">
          <button
            v-for="step in undoHistory"
            :key="step.index"
            type="button"
            :disabled="editSaving || step.invalid"
            @click="undoToStep(step)"
          >
            <span class="undo-history-index">{{ step.index }}</span>
            <span class="undo-history-label">{{ step.label }}</span>
          </button>
        </div>
        <p v-else class="undo-history-empty">暂无撤销记录</p>
      </div>

      <ItineraryTimeline
        :days="detail.days"
        :day-count="detail.dayCount || 0"
        editable
        :editing="editing"
        :day-end="params.dayEnd || ''"
        @replace="openReplace"
        @lock="toggleLock"
        @reorder="handleReorder"
        @remove="handleRemove"
        @stay="handleStay"
        @add="openAdd"
        @add-day="openAddDay"
        @remove-day="openRemoveDay"
        @insert-day="openInsertDay"
        @clear-day="openClearDay"
        @move="openMove"
        @travel-mode="handleTravelMode"
        @add-after="handleAddAfter"
        @lodging-time="handleLodgingTime"
      />

      <el-dialog
        v-model="replaceState.visible"
        :title="replaceState.lodging ? '更换酒店' : '替换这一站'"
        width="min(520px, 92vw)"
        align-center
      >
        <div class="replace-box">
          <p class="meta replace-current">
            当前：{{ replaceState.item?.poiName || '未命名地点' }}
            <template v-if="replaceState.lodging">（换酒店后入住时间与晚数不变）</template>
            <template v-else>（停留 {{ replaceState.item?.stayMinutes || 0 }} 分钟，替换后不变）</template>
          </p>
          <div class="replace-search">
            <el-input
              v-model="replaceState.keyword"
              :placeholder="replaceState.lodging ? '搜索酒店名称' : '搜索景点或餐厅名称'"
              clearable
              @keyup.enter="searchReplace"
              @clear="searchReplace"
            />
            <button class="btn btn--ghost replace-search-btn" type="button" @click="searchReplace">
              搜索
            </button>
          </div>

          <p v-if="replaceState.loading" class="meta replace-hint">搜索中…</p>
          <p v-else-if="!replaceState.results.length" class="meta replace-hint">
            没有找到匹配的地点，换个关键词试试
          </p>
          <ul v-else class="replace-list">
            <li v-for="poi in replaceState.results" :key="poi.id" class="replace-row">
              <div class="replace-info">
                <p class="replace-name">{{ poi.name }}</p>
                <p class="meta">
                  {{ [poi.categoryL2 || poi.categoryL1, poi.adname].filter(Boolean).join(' · ') }}
                </p>
              </div>
              <button
                class="btn btn--ghost replace-pick"
                type="button"
                :disabled="replaceSaving"
                @click="confirmReplace(poi)"
              >
                选这个
              </button>
            </li>
          </ul>
        </div>
      </el-dialog>

      <el-dialog
        v-model="addState.visible"
        :title="addState.afterItemId ? '添加点位 · 插到指定站点后' : '添加点位'"
        width="min(520px, 92vw)"
        align-center
      >
        <div class="replace-box">
          <p class="meta replace-current">
            添加到第 {{ addState.dayIndex }} 天{{ addState.afterItemId ? '，将插在所选站点之后' : '，默认排在住宿之前' }}，停留 90 分钟（餐饮 60 分钟）
          </p>
          <div class="replace-search">
            <el-input
              v-model="addState.keyword"
              placeholder="搜索景点或餐厅名称"
              clearable
              @keyup.enter="searchAdd"
              @clear="searchAdd"
            />
            <button class="btn btn--ghost replace-search-btn" type="button" @click="searchAdd">
              搜索
            </button>
          </div>

          <p v-if="addState.loading" class="meta replace-hint">搜索中…</p>
          <p v-else-if="!addState.results.length" class="meta replace-hint">
            没有找到可添加的地点，换个关键词试试
          </p>
          <ul v-else class="replace-list">
            <li v-for="poi in addState.results" :key="poi.id" class="replace-row">
              <div class="replace-info">
                <p class="replace-name">{{ poi.name }}</p>
                <p class="meta">
                  {{ [poi.categoryL2 || poi.categoryL1, poi.adname].filter(Boolean).join(' · ') }}
                </p>
              </div>
              <button
                class="btn btn--ghost replace-pick"
                type="button"
                :disabled="editSaving"
                @click="confirmAdd(poi)"
              >
                添加到第 {{ addState.dayIndex }} 天
              </button>
            </li>
          </ul>
        </div>
      </el-dialog>

      <el-dialog
        v-model="dayAddState.visible"
        :title="dayAddState.afterDayIndex == null ? '添加一天' : '插入一天'"
        width="min(520px, 92vw)"
        align-center
      >
        <div class="replace-box">
          <p class="meta replace-current">
            {{ dayAddState.afterDayIndex == null
              ? '将在行程末尾添加一天'
              : `将在第 ${dayAddState.afterDayIndex} 天之后插入一天` }}
          </p>
          <div class="lodging-mode">
            <button
              type="button"
              class="btn btn--ghost"
              :class="{ 'is-active': dayAddState.lodgingMode === 'reuse' }"
              @click="dayAddState.lodgingMode = 'reuse'"
            >
              沿用相邻酒店
            </button>
            <button
              type="button"
              class="btn btn--ghost"
              :class="{ 'is-active': dayAddState.lodgingMode === 'pick' }"
              @click="dayAddState.lodgingMode = 'pick'"
            >
              选择新酒店
            </button>
            <button
              type="button"
              class="btn btn--ghost"
              :class="{ 'is-active': dayAddState.lodgingMode === 'none' }"
              @click="dayAddState.lodgingMode = 'none'"
            >
              不加住宿
            </button>
          </div>
          <div v-if="dayAddState.lodgingMode === 'pick'" class="day-hotel-pick">
            <div class="replace-search">
              <el-input
                v-model="dayAddState.keyword"
                placeholder="搜索酒店名称"
                clearable
                @keyup.enter="searchHotel"
                @clear="searchHotel"
              />
              <button class="btn btn--ghost replace-search-btn" type="button" @click="searchHotel">
                搜索
              </button>
            </div>
            <p v-if="dayAddState.hotel" class="meta replace-hint">
              已选：{{ dayAddState.hotel.name }}
            </p>
            <p v-if="dayAddState.loading" class="meta replace-hint">搜索中…</p>
            <ul v-else-if="dayAddState.results.length" class="replace-list">
              <li v-for="poi in dayAddState.results" :key="poi.id" class="replace-row">
                <div class="replace-info">
                  <p class="replace-name">{{ poi.name }}</p>
                  <p class="meta">
                    {{ [poi.categoryL2 || poi.categoryL1, poi.adname].filter(Boolean).join(' · ') }}
                  </p>
                </div>
                <button
                  class="btn btn--ghost replace-pick"
                  type="button"
                  :disabled="editSaving"
                  @click="chooseHotel(poi)"
                >
                  {{ dayAddState.hotel?.id === poi.id ? '已选择' : '选这家' }}
                </button>
              </li>
            </ul>
            <p v-else class="meta replace-hint">没有找到酒店，换个关键词试试</p>
          </div>
        </div>
        <template #footer>
          <button class="btn btn--ghost" type="button" @click="dayAddState.visible = false">
            取消
          </button>
          <button class="btn" type="button" :disabled="editSaving" @click="confirmDayAdd">
            确认
          </button>
        </template>
      </el-dialog>
    </div>
  </section>
</template>

<style scoped>
.detail-page {
  padding-top: var(--sp-5);
}

.undo-remain {
  margin-left: 8px;
  color: var(--ink-3);
  font-style: normal;
}

.lodging-mode {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 12px 0;
}

.lodging-mode .is-active {
  border-color: var(--ink-2);
  color: var(--ink-1);
  font-weight: 600;
}

.back {
  padding: 0;
  font-size: 13px;
  color: var(--ink-2);
  transition: color var(--dur-fast) var(--ease);
}

.back:hover {
  color: var(--ink-1);
}

.detail-shell {
  max-width: 880px;
  margin: var(--sp-4) auto 0;
}

.edit-hint {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
  margin: 0 0 var(--sp-3);
  padding: 8px 14px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-size: 12px;
  line-height: 1.5;
}

.undo-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
  margin: 0 0 var(--sp-3);
  padding: 8px 14px;
  border: 1px dashed var(--line);
  border-radius: var(--r-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: 12px;
}

.undo-bar-actions {
  display: flex;
  gap: 8px;
}

.undo-bar button {
  padding: 3px 12px;
  border: 1px solid var(--line);
  border-radius: var(--r-pill);
  background: var(--surface);
  color: var(--brand);
  font-size: 12px;
  cursor: pointer;
}

.undo-bar button:hover:not(:disabled) {
  border-color: var(--brand);
}

.undo-bar button:disabled {
  cursor: default;
  opacity: 0.6;
}

.edit-undo {
  flex: none;
  padding: 2px 10px;
  border-radius: var(--r-pill);
  background: var(--surface);
  color: var(--accent-soft-ink);
  font-size: 11.5px;
}

.edit-undo-history.active {
  box-shadow: inset 0 0 0 1px var(--accent-soft-ink);
}

.undo-history {
  margin: 0 0 var(--sp-3);
  padding: 10px 14px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--surface);
}

.undo-history-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
  margin: 0 0 6px;
  color: var(--ink-2);
  font-size: 12px;
}

.undo-history-loading {
  color: var(--ink-3);
}

.undo-history-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.undo-history-list button {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 6px 10px;
  border: 1px solid transparent;
  border-radius: var(--r-sm);
  background: var(--surface-muted);
  color: var(--ink-1);
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
}

.undo-history-list button:hover:not(:disabled) {
  border-color: var(--accent-soft-ink);
}

.undo-history-list button:disabled {
  cursor: default;
  opacity: 0.6;
}

.undo-history-index {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-size: 11px;
}

.undo-history-label {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.undo-history-empty {
  margin: 0;
  color: var(--ink-3);
  font-size: 12px;
}

/* 头部 */
.head {
  padding: var(--sp-6) var(--sp-7);
}

.head-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-4);
}

.status {
  padding: 2px 8px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-size: 10.5px;
  line-height: 16px;
}

.status--warn {
  background: rgba(178, 94, 9, 0.12);
  color: #b25e09;
}

.head-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-3);
}

.head-title {
  margin-top: var(--sp-3);
}

.head .meta {
  margin-top: var(--sp-2);
}

.stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(64px, auto));
  gap: var(--sp-5);
  margin-top: var(--sp-5);
  padding-top: var(--sp-4);
  border-top: 1px solid var(--line);
}

.stat {
  display: grid;
  gap: 2px;
}

.stat-value {
  font-size: 17px;
  font-weight: 600;
  color: var(--ink-1);
  transition: color 0.25s ease;
}

.stat--pulse .stat-value {
  animation: stat-pulse 1.1s ease;
}

@keyframes stat-pulse {
  0% {
    color: var(--accent);
    transform: scale(1.08);
  }
  60% {
    color: var(--accent);
  }
  100% {
    color: var(--ink-1);
    transform: scale(1);
  }
}

/* 提示与参数 */
.notice {
  margin-top: var(--sp-4);
  padding: 10px 14px;
  border-radius: var(--r-md);
  font-size: 12.5px;
  line-height: 1.6;
}

.notice--warn {
  background: #fff4e5;
  color: #8a5300;
}

/* 行程关联门票 */
.booking {
  margin-top: var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
}

.booking-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--sp-3);
  flex-wrap: wrap;
}

.booking-head .info-title {
  margin-bottom: 0;
}

.booking-group {
  margin-top: var(--sp-4);
  padding-top: var(--sp-3);
  border-top: 1px solid var(--line);
}

.booking-poi {
  font-size: 13px;
  font-weight: 600;
}

.booking-poi:hover {
  color: var(--accent);
}

.booking-skus {
  display: grid;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
}

.booking-sku {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  padding: 8px 12px;
  border-radius: var(--r-sm);
  background: var(--surface-muted);
  border: 1px solid transparent;
}

.booking-sku--on {
  border-color: var(--accent);
  background: var(--surface);
}

.booking-pick {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex: 1;
  min-width: 0;
  cursor: pointer;
}

.booking-pick input {
  accent-color: var(--accent);
  flex: none;
}

.booking-qty {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: none;
}

.booking-qty button {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: var(--surface);
  border: 1px solid var(--line);
  font-size: 14px;
  line-height: 1;
  color: var(--ink-1);
}

.booking-qty button:hover {
  border-color: var(--accent);
  color: var(--accent);
}

.booking-qty .num {
  min-width: 16px;
  text-align: center;
  font-size: 12.5px;
}

.booking-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
  margin-top: var(--sp-4);
  padding-top: var(--sp-3);
  border-top: 1px solid var(--line);
}

.booking-foot-total {
  color: var(--ink-1);
  font-size: 15px;
}

.booking-sku-name {
  font-size: 12.5px;
  font-weight: 600;
  flex: none;
}

.booking-sku-product {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.booking-sku-price {
  font-size: 14px;
  font-weight: 600;
  flex: none;
}

.booking-packages {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-4);
  padding-top: var(--sp-3);
  border-top: 1px solid var(--line);
}

.booking-package {
  font-size: 12px;
  padding: 4px 10px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  color: var(--ink-1);
}

.booking-package:hover {
  color: var(--accent);
}

/* 出行天气样式见 ItineraryWeatherCard.vue */

/* 行程内 AI 调整弹窗 */
.assistant-dialog-sub { margin: 0 0 var(--sp-3); }
.assistant-quick { display: flex; flex-wrap: wrap; gap: var(--sp-2); }
.assistant-quick button { padding: 5px 10px; border: 1px solid var(--line); border-radius: var(--r-pill); background: var(--surface-muted); color: var(--ink-2); cursor: pointer; }
.assistant-quick button:hover { border-color: var(--accent); color: var(--accent); }
.assistant-form { display: flex; gap: var(--sp-2); margin-top: var(--sp-3); }
.assistant-form input { flex: 1; min-width: 0; padding: 9px 12px; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--surface); color: var(--ink-1); }
.assistant-result { margin-top: var(--sp-3); padding: var(--sp-3); border-radius: var(--r-sm); background: var(--surface-muted); color: var(--ink-1); line-height: 1.7; }
.assistant-results { margin: var(--sp-2) 0 0; padding-left: 20px; color: var(--ink-1); font-size: 13px; line-height: 1.8; }
.assistant-choices { display: flex; flex-direction: column; gap: var(--sp-2); margin-top: var(--sp-2); }
.assistant-choices button { text-align: left; padding: 8px 12px; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--surface); color: var(--ink-1); cursor: pointer; }
.assistant-choices button:hover:not(:disabled) { border-color: var(--brand); color: var(--brand); }
.assistant-choices .assistant-more { border-style: dashed; color: var(--ink-2); text-align: center; }
.assistant-warnings { margin-top: var(--sp-2); padding-left: 20px; color: var(--ink-2); font-size: 13px; line-height: 1.8; }
.assistant-undo { display: flex; align-items: center; justify-content: space-between; gap: var(--sp-2); margin-top: var(--sp-2); padding: 8px 12px; border: 1px dashed var(--line); border-radius: var(--r-sm); color: var(--ink-2); font-size: 13px; }
.assistant-undo button { padding: 4px 12px; border: 1px solid var(--line); border-radius: var(--r-pill); background: var(--surface); color: var(--brand); cursor: pointer; }
.assistant-undo button:hover:not(:disabled) { border-color: var(--brand); }
.assistant-hint { margin-top: var(--sp-3); }
.assistant-dialog-link {
  margin-top: var(--sp-2);
  padding: 0;
  color: var(--accent);
  font-size: 12.5px;
}

/* 排程讲解样式见 ItineraryExplanation.vue */
.assistant-error { margin-top: var(--sp-3); color: var(--danger); font-size: 13px; }

.guide {
  margin-top: var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
}

.guide-mask {
  display: grid;
  gap: 8px;
  margin-top: var(--sp-3);
  filter: blur(4px);
  user-select: none;
  color: var(--ink-3);
  font-size: 13px;
}

.guide-lock {
  margin-top: var(--sp-4);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
  flex-wrap: wrap;
}

.guide-content {
  margin: var(--sp-3) 0 0;
  white-space: pre-wrap;
  font-family: inherit;
  font-size: 13.5px;
  line-height: 1.8;
  color: var(--ink-2);
}

/* 分享 */
.share-card {
  margin-top: var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
}

.share-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
}

.share-head .info-title {
  margin-bottom: 0;
}

.share-state {
  padding: 1px 7px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-size: 10.5px;
  line-height: 16px;
}

.share-state--expired {
  background: #fdecea;
  color: #b3261e;
}

.share-expire {
  margin-top: var(--sp-2);
}

.share-link {
  display: flex;
  gap: var(--sp-3);
  margin-top: var(--sp-3);
}

.share-input {
  flex: 1;
  min-width: 0;
  height: 38px;
  padding: 0 12px;
  border: 1px solid var(--line-strong);
  border-radius: var(--r-md);
  background: var(--surface-muted);
  color: var(--ink-2);
  font: inherit;
  font-size: 12px;
}

.share-input:focus {
  outline: none;
  background: var(--surface);
  border-color: var(--accent);
  box-shadow: 0 0 0 3px rgba(0, 113, 227, 0.18);
}

.share-actions {
  display: flex;
  align-items: center;
  gap: var(--sp-4);
  margin-top: var(--sp-3);
}

.text-link {
  font-size: 12.5px;
  color: var(--accent);
}

.text-link:hover {
  color: var(--accent-hover);
}

.text-danger {
  font-size: 12.5px;
  color: #c0392b;
}

.text-danger:hover {
  color: #a93226;
}

.text-danger:disabled {
  opacity: 0.5;
  cursor: default;
}

.share-hint {
  margin-top: var(--sp-2);
}

.share-pdf {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  margin-top: var(--sp-3);
  padding-top: var(--sp-3);
  border-top: 1px solid var(--line);
}

.share-pdf-btn {
  flex: none;
  height: 30px;
  padding: 0 var(--sp-4);
  font-size: 12px;
}

.share-create {
  height: 34px;
  margin-top: var(--sp-3);
  padding: 0 var(--sp-5);
  font-size: 12.5px;
}

.info {
  margin-top: var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
}

.info-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-3);
  margin-bottom: var(--sp-3);
}

.info-row {
  display: flex;
  justify-content: space-between;
  gap: var(--sp-4);
  padding: 6px 0;
  font-size: 12.5px;
  line-height: 1.6;
}

.info-label {
  color: var(--ink-3);
  flex: none;
}

.info-value {
  color: var(--ink-1);
  text-align: right;
}

/* 替换站点 */
.replace-current {
  margin-bottom: var(--sp-3);
}

.replace-search {
  display: flex;
  gap: var(--sp-3);
}

.replace-search-btn {
  flex: none;
  height: 32px;
  padding: 0 var(--sp-4);
  font-size: 12px;
}

.replace-hint {
  margin-top: var(--sp-3);
}

.replace-list {
  margin-top: var(--sp-3);
  max-height: 320px;
  overflow-y: auto;
}

.replace-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-4);
  padding: 10px 0;
  border-top: 1px solid var(--line);
}

.replace-info {
  min-width: 0;
}

.replace-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-1);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.replace-pick {
  flex: none;
  height: 30px;
  padding: 0 var(--sp-4);
  font-size: 12px;
}

/* 骨架与空态 */
.skeleton-head {
  height: 190px;
  animation: pulse 1.4s ease-in-out infinite;
}

.skeleton-day {
  height: 180px;
  margin-top: var(--sp-4);
  animation: pulse 1.4s ease-in-out infinite;
}

.empty {
  max-width: 880px;
  margin: var(--sp-4) auto 0;
  padding: 64px 24px;
  text-align: center;
}

.empty-hint {
  margin: var(--sp-2) 0 var(--sp-5);
}

@keyframes pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.55;
  }
}

@media (max-width: 900px) {
  .head {
    padding: var(--sp-5);
  }

  .head-top {
    align-items: flex-start;
    flex-direction: column;
    gap: var(--sp-3);
  }

  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--sp-4);
  }

  .share-link {
    flex-direction: column;
    align-items: stretch;
  }

  .share-link .btn {
    width: 100%;
  }
}
</style>
