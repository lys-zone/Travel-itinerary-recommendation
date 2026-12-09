<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { planItinerary, saveItineraryPreview } from '@/api/itinerary'
import { parseIntent } from '@/api/assistant'
import { fetchProfile } from '@/api/user'
import { fetchPoiDetail, searchPois } from '@/api/poi'
import ItineraryExplanation from '@/components/ItineraryExplanation.vue'
import ItineraryMap from '@/components/ItineraryMap.vue'
import ItineraryTimeline from '@/components/ItineraryTimeline.vue'
import ItineraryWeatherCard from '@/components/ItineraryWeatherCard.vue'
import LocationPicker from '@/components/LocationPicker.vue'
import { useLocationStore } from '@/stores/location'

const PACE_OPTIONS = [
  { value: 'relaxed', label: '轻松' },
  { value: 'moderate', label: '适中' },
  { value: 'packed', label: '紧凑' },
]
const BUDGET_OPTIONS = [
  { value: 'low', label: '经济' },
  { value: 'medium', label: '舒适' },
  { value: 'high', label: '品质' },
]
const COMPANION_OPTIONS = [
  { value: 'solo', label: '独自出行' },
  { value: 'couple', label: '情侣同行' },
  { value: 'family', label: '家庭出游' },
  { value: 'friends', label: '朋友结伴' },
]
/** 与后端 ItineraryPlanRequest.lodgingPreference 枚举一致 */
const LODGING_OPTIONS = [
  { value: 'auto', label: '算法权衡', desc: '房价与搬行李取平衡' },
  { value: 'reuse', label: '少搬行李', desc: '优先全程同一家' },
  { value: 'cheap', label: '价格优先', desc: '优先更便宜' },
]
const MAX_MUST_PER_DAY = 3
const MAX_BUDGET_AMOUNT = 100000
const LODGING_VALUES = LODGING_OPTIONS.map((option) => option.value)
/** 与后端 UserService.CATEGORY_WHITELIST 保持一致 */
const CATEGORY_OPTIONS = ['风景名胜', '科教文化服务', '餐饮服务', '购物服务', '住宿服务']
const MAX_CATEGORIES = 5
const DAY_MIN = 1
const DAY_MAX = 15
const PACE_VALUES = PACE_OPTIONS.map((option) => option.value)
const BUDGET_VALUES = BUDGET_OPTIONS.map((option) => option.value)
const COMPANION_VALUES = COMPANION_OPTIONS.map((option) => option.value)

const route = useRoute()
const router = useRouter()
/** 出发地沿用首页/搜索的选择，保证推荐与规划使用同一原点 */
const location = useLocationStore()

const DEFAULT_DAYS = 3

function dateInput(offsetDays = 0) {
  const date = new Date()
  date.setDate(date.getDate() + offsetDays)
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

const form = reactive({
  days: DEFAULT_DAYS,
  pace: 'moderate',
  budgetLevel: 'medium',
  companion: 'solo',
  interests: [],
  startDate: dateInput(1),
  title: '',
  useAlns: true,
})

const assistant = ref(null)
const assistantExtra = ref('')
const assistantLoading = ref(false)
const assistantError = ref('')
const nightsOverride = ref(null)
const preferredTags = ref([])
const avoidTags = ref([])
const assistantBudgetScope = ref('')
const strictTagFilter = ref(false)

const generating = ref(false)
const saving = ref(false)
const elapsed = ref(0)
const result = ref(null)
const errorText = ref('')
const errorStatus = ref(0)
const resultEl = ref(null)
let timer = null
let queryTimer = null
/** query 回填完成前不写 URL，避免把画像默认值当成用户设置 */
const hydrated = ref(false)

/** 高级约束（TD-69）：默认收起，未填写的字段不会进入请求体 */
const advancedOpen = ref(false)
const advanced = reactive({
  lodgingPreference: 'auto',
  budgetAmount: null,
  /** 按天指定的必去点：下标 0 = 第 1 天，每天最多 3 个 */
  mustVisitDays: [],
  /** 按晚指定的酒店：下标 0 = 第 1 晚，null 表示自动选择 */
  lodgingNights: [],
  /** 「少搬行李」模式下的全程唯一酒店 */
  lodgingSingle: null,
  openMustDays: [],
  openLodgingNights: [],
  mustOptions: [],
  lodgingOptions: [],
  searchingMust: false,
  searchingLodging: false,
  loaded: false,
})

const nights = computed(() => Math.min(15, nightsOverride.value ?? Math.max(0, form.days - 1)))
const isReuseLodging = computed(() => advanced.lodgingPreference === 'reuse')
const selectedLodgingNights = computed(
  () => advanced.lodgingNights.slice(0, nights.value).filter(Boolean).length,
)
/** 按天指定必去点的已选总数 */
const selectedMustCount = computed(
  () => advanced.mustVisitDays
    .slice(0, form.days)
    .reduce((sum, day) => sum + (day?.length || 0), 0),
)

const advancedSummary = computed(() => {
  const parts = []
  if (selectedMustCount.value) parts.push(`必去 ${selectedMustCount.value} 处`)
  if (isReuseLodging.value && advanced.lodgingSingle) {
    parts.push('指定同一家酒店')
  } else if (!isReuseLodging.value && selectedLodgingNights.value) {
    parts.push(`指定 ${selectedLodgingNights.value} 晚酒店`)
  }
  if (Number(advanced.budgetAmount) > 0) parts.push('总预算')
  if (advanced.lodgingPreference !== 'auto') {
    parts.push(optionLabel(LODGING_OPTIONS, advanced.lodgingPreference))
  }
  return parts.length ? parts.join(' · ') : '必去点 / 酒店 / 总预算'
})

/** 晚数变化时同步酒店槽位，保留已有选择 */
function resizeLodgingNights() {
  const count = nights.value
  if (advanced.lodgingNights.length > count) {
    advanced.lodgingNights.splice(count)
  }
  while (advanced.lodgingNights.length < count) {
    advanced.lodgingNights.push(null)
  }
}

watch(nights, resizeLodgingNights, { immediate: true })

/** 天数变化时同步必去点槽位，保留已有选择 */
function resizeMustVisitDays() {
  const count = form.days
  if (advanced.mustVisitDays.length > count) {
    advanced.mustVisitDays.splice(count)
  }
  while (advanced.mustVisitDays.length < count) {
    advanced.mustVisitDays.push([])
  }
}

watch(() => form.days, resizeMustVisitDays, { immediate: true })
const view = computed(() => {
  if (generating.value) return 'loading'
  if (errorText.value) return 'error'
  if (result.value) return 'result'
  return 'form'
})

const optionLabel = (options, value, fallback = '') =>
  options.find((item) => item.value === value)?.label || fallback

const summary = computed(() => result.value?.summary || null)
const days = computed(() => result.value?.days || [])
/** 预览态：有 previewId 且未落库（没有 id） */
const isPreview = computed(() => Boolean(result.value?.previewId) && !result.value?.id)

const totals = computed(() => {
  const s = summary.value
  if (s) {
    return {
      cost: Number(s.totalCost) || 0,
      travel: Number(s.totalTravelMinutes) || 0,
      distance: Number(s.totalDistanceM) || 0,
      pois: Number(s.totalPois) || 0,
    }
  }
  // summary 缺失时兜底按天汇总（与落库口径一致）
  let cost = 0
  let travel = 0
  let distance = 0
  let pois = 0
  for (const day of days.value) {
    cost += Number(day.cost) || 0
    travel += Number(day.travelMinutes) || 0
    distance += Number(day.distanceM) || 0
    pois += (day.items || []).filter((item) => item.itemType !== 'lodging').length
  }
  return { cost, travel, distance, pois }
})

/** 算法实际生效的默认口径，与助手对话卡片的「默认假设」对齐 */
const assumptions = computed(() => {
  if (!result.value) return []
  const p = result.value.params || {}
  const list = []
  if (p.dayStart && p.dayEnd) list.push(`每天 ${p.dayStart}–${p.dayEnd} 可安排`)
  const maxPois = Number(p.maxPois)
  if (maxPois > 0) list.push(`每天最多 ${maxPois} 个点`)
  if ((p.lodgingPreference || 'auto') === 'auto') list.push('住宿按价格与搬行李权衡')
  return list
})

const resultMeta = computed(() => {  if (!result.value) return ''
  const p = result.value.params || {}
  const parts = []
  const start = p.startDate || days.value[0]?.date
  if (start) parts.push(`${start} 起`)
  parts.push(`${p.days ?? form.days} 天 ${p.nights ?? nights.value} 晚`)
  if (p.pace) parts.push(optionLabel(PACE_OPTIONS, p.pace))
  if (p.budgetLevel) parts.push(`${optionLabel(BUDGET_OPTIONS, p.budgetLevel)}预算`)
  if (p.companion) parts.push(optionLabel(COMPANION_OPTIONS, p.companion))
  if (Number(p.budgetAmount) > 0) parts.push(`总预算 ¥${Math.round(Number(p.budgetAmount))}`)
  if (p.lodgingPreference && p.lodgingPreference !== 'auto') {
    parts.push(optionLabel(LODGING_OPTIONS, p.lodgingPreference))
  }
  const fixedNights = Array.isArray(p.lodgingPoiIds)
    ? p.lodgingPoiIds.filter(Boolean).length
    : 0
  if (fixedNights) parts.push(`指定 ${fixedNights} 晚酒店`)
  const mustVisit = p.mustVisit || p.mustVisitIds
  if (Array.isArray(mustVisit) && mustVisit.length) parts.push(`必去 ${mustVisit.length} 处`)
  return parts.join(' · ')
})

const resultStatus = computed(() => {
  const s = summary.value
  if (isPreview.value) {
    return s && s.feasible === false
      ? { text: '预览 · 有约束未满足', warn: true }
      : { text: '预览 · 未保存', warn: false }
  }
  if (s && s.feasible === false) return { text: '草稿 · 有约束未满足', warn: true }
  return { text: '已生成', warn: false }
})

const notices = computed(() => {
  if (!result.value) return []
  const list = []
  const s = summary.value
  if (isPreview.value) {
    list.push({ type: 'info', text: '当前为预览结果，点击「保存行程」后才会出现在「我的行程」中。' })
  }
  if (s && s.feasible === false) {
    if (s.reason) list.push({ type: 'warn', text: s.reason })
    if (s.overBudgetDays?.length) {
      const budget = s.budgetPerDay ? `（每日约 ¥${Math.round(s.budgetPerDay)}）` : ''
      list.push({
        type: 'warn',
        text: `第 ${s.overBudgetDays.join('、')} 天超出日预算${budget}，可提高预算或减少天数。`,
      })
    }
    if (s.unmetMustVisit?.length) {
      list.push({ type: 'warn', text: `有 ${s.unmetMustVisit.length} 个必去点未能排入，请放宽天数或预算。` })
    }
    if (!s.reason && !s.overBudgetDays?.length && !s.unmetMustVisit?.length) {
      list.push({ type: 'warn', text: '部分硬约束未完全满足，建议调整预算或天数后重试。' })
    }
  }
  if (s?.lodgingNotices?.length) {
    s.lodgingNotices.forEach((text) => list.push({ type: 'info', text }))
  }
  if (result.value.alns?.stoppedEarly) {
    list.push({ type: 'info', text: '长行程已触发 12 秒求解预算，返回当前最优解。' })
  }
  return list
})

const errorHint = computed(() => {
  if (errorStatus.value === 409) return '上一次生成还在进行中，稍等几秒即可。'
  if (errorStatus.value === 429) return '当前生成任务较多，建议稍后再试。'
  if (errorStatus.value === 422) return '可以尝试减少天数、放宽预算或减少兴趣类别。'
  if (errorStatus.value === 503) return '算法服务暂时不可用，请稍后重试。'
  return ''
})

const money = (value) => `¥${Math.round(Number(value) || 0)}`
const distanceText = (meters) => {
  const value = Number(meters) || 0
  if (value <= 0) return '0 m'
  return value >= 1000 ? `${(value / 1000).toFixed(1)} km` : `${Math.round(value)} m`
}

function disabledDate(date) {
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  return date.getTime() < today.getTime()
}

function toggleCategory(name) {
  const index = form.interests.indexOf(name)
  if (index >= 0) {
    form.interests.splice(index, 1)
    return
  }
  if (form.interests.length >= MAX_CATEGORIES) {
    ElMessage.warning(`最多选择 ${MAX_CATEGORIES} 个类别`)
    return
  }
  form.interests.push(name)
}

function bumpDays(delta) {
  form.days = Math.min(DAY_MAX, Math.max(DAY_MIN, form.days + delta))
  nightsOverride.value = null
}

/** 读取首页暂存的理解结果；query 只负责可分享参数，完整提示留在本次会话 */
function restoreAssistant() {
  try {
    const saved = JSON.parse(sessionStorage.getItem('travel_assistant') || 'null')
    if (saved?.result?.slots) {
      assistant.value = saved.result
      applyAssistantSlots(saved.result)
    }
  } catch {
    sessionStorage.removeItem('travel_assistant')
  }
}

function applyAssistantSlots(result) {
  const slots = result.slots || {}
  if (Number.isInteger(slots.days) && slots.days >= DAY_MIN && slots.days <= DAY_MAX) {
    form.days = slots.days
  }
  if (Number.isInteger(slots.nights) && slots.nights >= 0 && slots.nights <= DAY_MAX) {
    nightsOverride.value = slots.nights
  }
  if (PACE_VALUES.includes(slots.pace)) form.pace = slots.pace
  if (BUDGET_VALUES.includes(slots.budgetLevel)) form.budgetLevel = slots.budgetLevel
  if (COMPANION_VALUES.includes(slots.companion)) form.companion = slots.companion
  if (Array.isArray(slots.interests)) {
    const interests = [...new Set(slots.interests)].filter((name) => CATEGORY_OPTIONS.includes(name)).slice(0, MAX_CATEGORIES)
    if (interests.length) form.interests = interests
  }
  const avoid = Array.isArray(slots.avoidTags) ? [...new Set(slots.avoidTags)] : []
  avoidTags.value = avoid
  if (Array.isArray(slots.preferredTags)) {
    preferredTags.value = [...new Set(slots.preferredTags)].filter((tag) => !avoid.includes(tag))
    strictTagFilter.value = preferredTags.value.length > 0
  }
  assistantBudgetScope.value = slots.budgetScope === 'per_person' ? 'per_person' : ''
  // 人均预算不能直接当总预算用，等用户确认人数后再换算
  if (Number(slots.budgetAmount) > 0 && slots.budgetScope !== 'per_person') {
    advanced.budgetAmount = Math.min(Number(slots.budgetAmount), MAX_BUDGET_AMOUNT)
  }
  if (LODGING_VALUES.includes(slots.lodgingPreference)) setLodgingPreference(slots.lodgingPreference)
  if (/^\d{4}-\d{2}-\d{2}$/.test(slots.startDate || '')) form.startDate = slots.startDate
}

/** 追问直接落到表单，避免再走一轮模型解析 */
function answerAssistantClarification(item, option) {
  if (!assistant.value) return
  if (item.field === 'days') {
    const days = Number(option.value)
    if (Number.isInteger(days) && days >= DAY_MIN && days <= DAY_MAX) {
      form.days = days
      nightsOverride.value = null
    }
  } else if (item.field === 'pace' && PACE_VALUES.includes(option.value)) {
    form.pace = option.value
  } else if (item.field === 'companion' && COMPANION_VALUES.includes(option.value)) {
    form.companion = option.value
  }
  assistant.value.clarifications = (assistant.value.clarifications || [])
    .filter((row) => row.field !== item.field)
  try {
    const saved = JSON.parse(sessionStorage.getItem('travel_assistant') || 'null')
    if (saved) {
      saved.result = assistant.value
      sessionStorage.setItem('travel_assistant', JSON.stringify(saved))
    }
  } catch {
    // 本地暂存不可用时不影响当前表单
  }
}

async function reparseAssistant() {
  if (!assistantExtra.value.trim() || assistantLoading.value) return
  assistantLoading.value = true
  assistantError.value = ''
  try {
    const original = sessionStorage.getItem('travel_assistant') || ''
    let text = assistantExtra.value.trim()
    try {
      text = `${JSON.parse(original).text || ''}，${text}`
    } catch {
      // 没有原句时直接解析补充内容
    }
    const res = await parseIntent(text, location.start.lng, location.start.lat)
    assistant.value = res.data
    sessionStorage.setItem('travel_assistant', JSON.stringify({ text, result: res.data }))
    applyAssistantSlots(res.data)
    assistantExtra.value = ''
  } catch (error) {
    assistantError.value = error.message || '重新理解失败，请手动修改下方表单'
  } finally {
    assistantLoading.value = false
  }
}

function dismissAssistant() {
  assistant.value = null
  sessionStorage.removeItem('travel_assistant')
}

function poiOption(item) {
  return {
    value: item.id,
    label: item.name,
    meta: [item.categoryL1, item.adname].filter(Boolean).join(' · '),
  }
}

/** 必去点候选：按关键词远程搜索，保留已选项避免标签回显丢失 */
async function searchMustPois(keyword) {
  if (advanced.searchingMust) return
  advanced.searchingMust = true
  try {
    const res = await searchPois({ keyword: keyword?.trim() || undefined, size: 10 })
    const picked = new Map(
      advanced.mustVisitDays.flat().filter(Boolean).map((item) => [item.value, item]),
    )
    const list = (res.data.list || []).map(poiOption)
    advanced.mustOptions = [
      ...picked.values(),
      ...list.filter((item) => !picked.has(item.value)),
    ]
  } catch {
    // 候选加载失败不打断填写，保留旧候选
  } finally {
    advanced.searchingMust = false
  }
}

/** 指定酒店候选：只搜住宿服务 */
async function searchLodging(keyword) {
  if (advanced.searchingLodging) return
  advanced.searchingLodging = true
  try {
    const res = await searchPois({
      keyword: keyword?.trim() || undefined,
      category: '住宿服务',
      size: 10,
    })
    const picked = new Map(
      advanced.lodgingNights.filter(Boolean).map((item) => [item.value, item]),
    )
    if (advanced.lodgingSingle) {
      picked.set(advanced.lodgingSingle.value, advanced.lodgingSingle)
    }
    const list = (res.data.list || []).map(poiOption)
    advanced.lodgingOptions = [
      ...picked.values(),
      ...list.filter((item) => !picked.has(item.value)),
    ]
  } catch {
    // 同上
  } finally {
    advanced.searchingLodging = false
  }
}

function clearLodgingNight(index) {
  advanced.lodgingNights[index] = null
}

function clearAllLodging() {
  advanced.lodgingNights.splice(0, advanced.lodgingNights.length, ...Array(nights.value).fill(null))
  advanced.lodgingSingle = null
  advanced.openLodgingNights = []
}

/** 切换住宿偏好：少搬行李只保留一家酒店，切回其他模式则清掉单酒店 */
function setLodgingPreference(value) {
  const leavingReuse = advanced.lodgingPreference === 'reuse'
  if (value === 'reuse') {
    advanced.lodgingSingle = advanced.lodgingSingle
      || advanced.lodgingNights.find(Boolean)
      || null
    advanced.lodgingNights.splice(0, advanced.lodgingNights.length, ...Array(nights.value).fill(null))
    advanced.openLodgingNights = []
  } else if (leavingReuse) {
    advanced.lodgingSingle = null
  }
  advanced.lodgingPreference = value
}

function toggleAdvanced() {
  advancedOpen.value = !advancedOpen.value
  if (advancedOpen.value && !advanced.loaded) {
    advanced.loaded = true
    searchMustPois('')
    searchLodging('')
  }
}

async function loadProfileDefaults() {
  try {
    const res = await fetchProfile()
    const p = res.data
    if (!p) return
    // 只填充仍处于默认值的字段，避免覆盖用户已经手动改过的选项
    if (form.pace === 'moderate' && p.pace) form.pace = p.pace
    if (form.budgetLevel === 'medium' && p.budgetLevel) form.budgetLevel = p.budgetLevel
    if (form.companion === 'solo' && p.companion) form.companion = p.companion
    if (form.days === DEFAULT_DAYS && p.preferredDays) form.days = p.preferredDays
    if (!form.interests.length && p.categories?.length) form.interests = [...p.categories]
  } catch {
    // 画像拉取失败不影响生成，保持默认值
  }
}

/**
 * 从详情页「重新规划」带入的偏好：只接受合法值，且优先于画像默认值。
 * 出发日期不回填，避免旧日期已过去；高级约束按 id 回填后再补名称。
 */
async function applyQuery() {
  const q = route.query
  const days = Number(q.days)
  if (Number.isInteger(days) && days >= DAY_MIN && days <= DAY_MAX) {
    form.days = days
  }
  const nightCount = Number(q.nights)
  if (q.preferredTags) preferredTags.value = [...new Set(String(q.preferredTags).split(',').filter(Boolean))]
  if (q.avoidTags) {
    avoidTags.value = [...new Set(String(q.avoidTags).split(',').filter(Boolean))]
    preferredTags.value = preferredTags.value.filter((tag) => !avoidTags.value.includes(tag))
  }
  strictTagFilter.value = q.strictTagFilter === 'true'
  if (Number.isInteger(nightCount) && nightCount >= 0 && nightCount <= DAY_MAX) {
    nightsOverride.value = nightCount
  }
  if (PACE_VALUES.includes(q.pace)) form.pace = q.pace
  if (BUDGET_VALUES.includes(q.budgetLevel)) form.budgetLevel = q.budgetLevel
  if (COMPANION_VALUES.includes(q.companion)) form.companion = q.companion
  if (typeof q.interests === 'string') {
    const picked = [
      ...new Set(
        q.interests
          .split(',')
          .map((name) => name.trim())
          .filter((name) => CATEGORY_OPTIONS.includes(name)),
      ),
    ].slice(0, MAX_CATEGORIES)
    if (picked.length) form.interests = picked
  }
  if (typeof q.title === 'string') {
    form.title = q.title.trim().slice(0, 64)
  }
  if (q.alns === '0') form.useAlns = false
  if (typeof q.startDate === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(q.startDate)) {
    form.startDate = q.startDate
  }

  const amount = Number(q.budgetAmount)
  if (Number.isFinite(amount) && amount > 0 && q.budgetScope !== 'per_person') {
    advanced.budgetAmount = Math.min(Math.round(amount), MAX_BUDGET_AMOUNT)
  }
  if (q.budgetScope === 'per_person') assistantBudgetScope.value = 'per_person'
  if (LODGING_VALUES.includes(q.lodgingPreference)) {
    advanced.lodgingPreference = q.lodgingPreference
  }
  const mustGroups = parseMustVisitQuery(q.mustVisit)
  let lodgingIds = []
  if (typeof q.lodging === 'string' && q.lodging) {
    const parts = q.lodging.split(',').slice(0, nights.value)
    lodgingIds = parts.map((raw) => {
      const id = Number(raw)
      return Number.isInteger(id) && id > 0 ? id : null
    })
    // 兼容旧链接：只有一个 id 表示每晚都住这家
    if (parts.length === 1 && lodgingIds[0]) {
      lodgingIds = Array.from({ length: nights.value }, () => lodgingIds[0])
    }
  }
  await hydrateAdvanced(mustGroups, lodgingIds)
}

/**
 * 解析必去点 URL：`1,2|3` 表示第 1 天 1/2、第 2 天 3；
 * 兼容旧链接与详情页「加入行程」的平铺 ID，按每天 3 个顺次落天。
 */
function parseMustVisitQuery(raw) {
  if (typeof raw !== 'string' || !raw) return []
  const toIds = (text) => text
    .split(',')
    .map((value) => Number(value))
    .filter((id) => Number.isInteger(id) && id > 0)
  if (raw.includes('|')) {
    return raw.split('|').slice(0, DAY_MAX).map(toIds)
  }
  const ids = [...new Set(toIds(raw))]
  const groups = []
  for (let i = 0; i < ids.length; i += MAX_MUST_PER_DAY) {
    groups.push(ids.slice(i, i + MAX_MUST_PER_DAY))
  }
  return groups
}

/** 回填高级约束：按 id 拉详情补名称，失败的保留 id 提示，仍可提交 */
async function hydrateAdvanced(mustGroups = [], lodgingIds = []) {
  const load = async (id) => {
    try {
      const res = await fetchPoiDetail(id)
      const poi = res.data?.poi
      if (!poi) return null
      return poiOption({
        id: poi.id,
        name: poi.name,
        categoryL1: poi.categoryL1,
        adname: poi.adname,
      })
    } catch {
      return { value: id, label: `POI #${id}`, meta: '详情不可用' }
    }
  }
  const mustIds = [...new Set(mustGroups.flat())]
  if (mustIds.length) {
    const loaded = (await Promise.all(mustIds.map(load))).filter(Boolean)
    const byId = new Map(loaded.map((item) => [item.value, item]))
    const slots = Array.from({ length: form.days }, (_, index) => (
      (mustGroups[index] || [])
        .slice(0, MAX_MUST_PER_DAY)
        .map((id) => byId.get(id) || { value: id, label: `POI #${id}`, meta: '详情不可用' })
        .filter(Boolean)
    ))
    advanced.mustVisitDays.splice(0, advanced.mustVisitDays.length, ...slots)
    advanced.mustOptions = [...byId.values()]
  }
  const hotelIds = [...new Set(lodgingIds.filter(Boolean))]
  if (hotelIds.length) {
    const loaded = await Promise.all(hotelIds.map(load))
    const byId = new Map(loaded.filter(Boolean).map((item) => [item.value, item]))
    if (isReuseLodging.value) {
      const first = lodgingIds.find(Boolean)
      advanced.lodgingSingle = first
        ? byId.get(first) || { value: first, label: `POI #${first}`, meta: '详情不可用' }
        : null
      advanced.lodgingNights.splice(
        0, advanced.lodgingNights.length, ...Array(nights.value).fill(null))
    } else {
      const slots = Array.from({ length: nights.value }, (_, index) => {
        const id = lodgingIds[index]
        return id ? byId.get(id) || { value: id, label: `POI #${id}`, meta: '详情不可用' } : null
      })
      advanced.lodgingNights.splice(0, advanced.lodgingNights.length, ...slots)
    }
    advanced.lodgingOptions = [...byId.values()]
  }
  if (mustIds.length || hotelIds.length) {
    advancedOpen.value = true
    advanced.loaded = true
  }
}

/** 当前表单 → URL（只放有效值），刷新或复制链接可还原 */
function buildQuery() {
  const query = {
    days: String(form.days),
    nights: String(nights.value),
    pace: form.pace,
    budgetLevel: form.budgetLevel,
    companion: form.companion,
  }
  if (form.interests.length) query.interests = form.interests.join(',')
  if (preferredTags.value.length) {
    query.preferredTags = preferredTags.value.join(',')
    query.strictTagFilter = String(strictTagFilter.value)
  }
  if (form.title.trim()) query.title = form.title.trim()
  if (form.startDate) query.startDate = form.startDate
  if (!form.useAlns) query.alns = '0'
  const amount = Math.round(Number(advanced.budgetAmount) || 0)
  if (amount > 0) query.budgetAmount = String(Math.min(amount, MAX_BUDGET_AMOUNT))
  if (advanced.lodgingPreference !== 'auto') query.lodgingPreference = advanced.lodgingPreference
  if (isReuseLodging.value) {
    if (advanced.lodgingSingle) query.lodging = String(advanced.lodgingSingle.value)
  } else if (selectedLodgingNights.value) {
    query.lodging = advanced.lodgingNights
      .slice(0, nights.value)
      .map((item) => (item ? item.value : ''))
      .join(',')
  }
  const mustGroups = advanced.mustVisitDays
    .slice(0, form.days)
    .map((day) => (day || []).map((item) => item.value).join(','))
  if (mustGroups.some(Boolean)) query.mustVisit = mustGroups.join('|')
  return query
}

/** query 归一化成「键排序 + 值转字符串」，便于判断是否真的需要写 URL */
function normalizeQuery(source) {
  return Object.keys(source)
    .sort()
    .reduce((acc, key) => {
      const value = source[key]
      acc[key] = Array.isArray(value) ? value.join(',') : String(value ?? '')
      return acc
    }, {})
}

/** 表单改动防抖写回 URL；值未变化时跳过，避免无意义的 replace */
function syncQuery() {
  clearTimeout(queryTimer)
  queryTimer = setTimeout(() => {
    const next = buildQuery()
    const same =
      JSON.stringify(normalizeQuery(route.query)) === JSON.stringify(normalizeQuery(next))
    if (!same) router.replace({ path: route.path, query: next })
  }, 250)
}

watch(
  () => [
    form.days,
    nights.value,
    form.pace,
    form.budgetLevel,
    form.companion,
    form.interests.join(','),
    form.title,
    form.useAlns,
    advanced.budgetAmount,
    advanced.lodgingPreference,
    isReuseLodging.value
      ? advanced.lodgingSingle?.value ?? ''
      : advanced.lodgingNights.map((item) => item?.value ?? '').join(','),
    advanced.mustVisitDays
      .map((day) => (day || []).map((item) => item.value).join(','))
      .join('|'),
  ],
  () => {
    if (hydrated.value) syncQuery()
  },
  // 同步执行：query 回填阶段 hydrated 仍为 false，不会被误当成用户修改
  { flush: 'sync' },
)

async function generate() {
  if (generating.value) return
  generating.value = true
  errorText.value = ''
  errorStatus.value = 0
  result.value = null
  elapsed.value = 0
  timer = setInterval(() => {
    elapsed.value += 1
  }, 1000)
  try {
    const payload = {
      days: form.days,
      nights: nights.value,
      pace: form.pace,
      budgetLevel: form.budgetLevel,
      companion: form.companion,
      interests: form.interests.length ? form.interests : undefined,
      preferredTags: preferredTags.value.length ? preferredTags.value : undefined,
      avoidTags: avoidTags.value.length ? avoidTags.value : undefined,
      strictTagFilter: strictTagFilter.value,
      startDate: form.startDate || undefined,
      startLng: location.start.lng,
      startLat: location.start.lat,
      useAlns: form.useAlns,
      // 先预览：不落库，用户确认后再调用保存接口
      preview: true,
      title: form.title.trim() || undefined,
    }
    // 高级约束：只传用户真正设置的项，避免无谓改变请求参数
    const mustByDay = advanced.mustVisitDays
      .slice(0, form.days)
      .map((day) => (day || []).map((item) => item.value))
    if (mustByDay.some((ids) => ids.length)) {
      payload.mustVisitByDay = mustByDay
    }
    if (isReuseLodging.value && advanced.lodgingSingle) {
      payload.lodgingPoiIds = Array.from(
        { length: nights.value }, () => advanced.lodgingSingle.value)
    } else if (!isReuseLodging.value && selectedLodgingNights.value) {
      payload.lodgingPoiIds = advanced.lodgingNights
        .slice(0, nights.value)
        .map((item) => item?.value ?? null)
    }
    if (advanced.lodgingPreference !== 'auto') {
      payload.lodgingPreference = advanced.lodgingPreference
    }
    const amount = Math.round(Number(advanced.budgetAmount) || 0)
    if (amount > 0) payload.budgetAmount = Math.min(amount, MAX_BUDGET_AMOUNT)

    const res = await planItinerary(payload)
    result.value = res.data
    await nextTick()
    resultEl.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  } catch (error) {
    errorText.value = error.message || '生成失败，请稍后重试'
    errorStatus.value = error.status || 0
  } finally {
    if (timer) {
      clearInterval(timer)
      timer = null
    }
    generating.value = false
  }
}

/** 保存预览结果：成功后才产生行程记录 */
async function savePlan() {
  if (!isPreview.value || saving.value) return
  saving.value = true
  try {
    const res = await saveItineraryPreview({
      previewId: result.value.previewId,
      title: result.value.title,
    })
    result.value = res.data
    ElMessage.success('行程已保存')
    await nextTick()
    resultEl.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  } catch (error) {
    // 404/409 表示预览过期或已被保存，提示后仍可重新生成
    if (error.status === 404 || error.status === 409 || error.status === 410) {
      ElMessage.warning(error.message || '预览已过期，请重新生成')
    } else {
      ElMessage.error(error.message || '保存失败，请稍后重试')
    }
  } finally {
    saving.value = false
  }
}

function backToForm() {
  result.value = null
  errorText.value = ''
  errorStatus.value = 0
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

onMounted(async () => {
  await loadProfileDefaults()
  await applyQuery()
  restoreAssistant()
  hydrated.value = true
})
onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
  clearTimeout(queryTimer)
})
</script>

<template>
  <section class="page plan-page">
    <header class="page-head">
      <h1 class="display">{{ view === 'result' ? '行程方案' : '规划行程' }}</h1>
      <p class="meta sub">
        {{ view === 'result' ? '已按你的偏好排好逐日路线' : '设置偏好，自动排出逐日路线与交通' }}
      </p>
    </header>

    <section v-if="assistant" class="card assistant-card" aria-labelledby="assistant-understanding">
      <div class="assistant-head">
        <div>
          <p class="section-title" id="assistant-understanding">AI 理解成…</p>
          <p class="meta">{{ assistant.understood }}</p>
      <p v-if="preferredTags.length" class="meta">自然偏好：{{ preferredTags.join('、') }}（景点硬过滤）</p>
      <p v-if="avoidTags.length" class="meta">避开：{{ avoidTags.join('、') }}（景点硬过滤）</p>
      <p v-if="assistantBudgetScope === 'per_person' && assistant.slots?.budgetAmount" class="meta">
        人均预算 ¥{{ assistant.slots.budgetAmount }}，未提供人数，暂不设置总预算上限。
      </p>
        </div>
        <button class="btn btn--ghost" type="button" @click="dismissAssistant">收起</button>
      </div>
      <div class="assistant-edit">
        <label>天数
          <select v-model="form.days" aria-label="AI 理解的天数">
            <option v-for="day in 15" :key="day" :value="day">{{ day }} 天</option>
          </select>
        </label>
        <label>节奏
          <select v-model="form.pace" aria-label="AI 理解的节奏">
            <option v-for="option in PACE_OPTIONS" :key="option.value" :value="option.value">{{ option.label }}</option>
          </select>
        </label>
        <label>预算
          <select v-model="form.budgetLevel" aria-label="AI 理解的预算">
            <option v-for="option in BUDGET_OPTIONS" :key="option.value" :value="option.value">{{ option.label }}</option>
          </select>
        </label>
        <label>同行人
          <select v-model="form.companion" aria-label="AI 理解的同行人">
            <option v-for="option in COMPANION_OPTIONS" :key="option.value" :value="option.value">{{ option.label }}</option>
          </select>
        </label>
      </div>
      <div class="assistant-edit assistant-edit--interests">
        <button
          v-for="name in CATEGORY_OPTIONS"
          :key="name"
          class="option"
          :class="{ active: form.interests.includes(name) }"
          type="button"
          :aria-pressed="form.interests.includes(name)"
          @click="toggleCategory(name)"
        >
          {{ name }}
        </button>
      </div>
      <p v-for="warning in assistant.warnings" :key="warning" class="assistant-warning">{{ warning }}</p>
      <div v-if="assistant.clarifications?.length" class="assistant-edit assistant-edit--asks">
        <div v-for="item in assistant.clarifications" :key="item.field" class="assistant-ask">
          <span class="meta">{{ item.question }}</span>
          <button
            v-for="option in item.options"
            :key="option.value"
            class="option"
            type="button"
            @click="answerAssistantClarification(item, option)"
          >
            {{ option.label }}
          </button>
        </div>
      </div>
      <p v-if="assistant.needsConfirm" class="meta">识别把握一般，请确认下方表单后再生成。</p>
      <div class="assistant-reparse">
        <input v-model="assistantExtra" maxlength="200" placeholder="补充一句，例如：预算改成1500元" aria-label="补充旅行需求" />
        <button class="btn btn--ghost" type="button" :disabled="assistantLoading || !assistantExtra.trim()" @click="reparseAssistant">
          {{ assistantLoading ? '重新理解…' : '重新理解' }}
        </button>
      </div>
      <p v-if="assistantError" class="assistant-warning" role="alert">{{ assistantError }}</p>
    </section>

    <div class="plan-shell">
      <!-- 表单 -->
      <template v-if="view === 'form'">
        <div class="card section">
          <p class="section-title">行程信息</p>

          <div class="field">
            <span class="field-label">游玩天数</span>
            <div class="options">
              <div class="stepper">
                <button
                  class="step-btn"
                  type="button"
                  aria-label="减少一天"
                  :disabled="form.days <= DAY_MIN"
                  @click="bumpDays(-1)"
                >
                  −
                </button>
                <span class="step-value num">{{ form.days }} 天</span>
                <button
                  class="step-btn"
                  type="button"
                  aria-label="增加一天"
                  :disabled="form.days >= DAY_MAX"
                  @click="bumpDays(1)"
                >
                  +
                </button>
              </div>
              <span class="meta">含 {{ nights }} 晚住宿</span>
            </div>
          </div>

          <div class="field">
            <span class="field-label">出发地</span>
            <div class="options">
              <LocationPicker />
              <span class="meta">行程从该点开始，首页与搜索同样使用</span>
            </div>
          </div>

          <div class="field">
            <span class="field-label">出发日期</span>
            <div class="options">
              <el-date-picker
                v-model="form.startDate"
                class="date-field"
                type="date"
                value-format="YYYY-MM-DD"
                placeholder="选择出发日期"
                aria-label="出发日期"
                :disabled-date="disabledDate"
              />
            </div>
          </div>

          <div class="field">
            <span class="field-label">行程标题</span>
            <div class="options">
              <el-input
                v-model.trim="form.title"
                class="title-field"
                maxlength="64"
                placeholder="不填则使用「杭州 N 日游」"
                aria-label="行程标题"
              />
            </div>
          </div>
        </div>

        <div class="card section">
          <p class="section-title">偏好设置</p>

          <div class="field">
            <span class="field-label">旅行节奏</span>
            <div class="options">
              <button
                v-for="option in PACE_OPTIONS"
                :key="option.value"
                class="option"
                :class="{ active: form.pace === option.value }"
                type="button"
                :aria-pressed="form.pace === option.value"
                @click="form.pace = option.value"
              >
                {{ option.label }}
              </button>
            </div>
          </div>

          <div class="field">
            <span class="field-label">预算水平</span>
            <div class="options">
              <button
                v-for="option in BUDGET_OPTIONS"
                :key="option.value"
                class="option"
                :class="{ active: form.budgetLevel === option.value }"
                type="button"
                :aria-pressed="form.budgetLevel === option.value"
                @click="form.budgetLevel = option.value"
              >
                {{ option.label }}
              </button>
            </div>
          </div>

          <div class="field">
            <span class="field-label">同行人</span>
            <div class="options">
              <button
                v-for="option in COMPANION_OPTIONS"
                :key="option.value"
                class="option"
                :class="{ active: form.companion === option.value }"
                type="button"
                :aria-pressed="form.companion === option.value"
                @click="form.companion = option.value"
              >
                {{ option.label }}
              </button>
            </div>
          </div>

          <div class="field">
            <span class="field-label">兴趣类别</span>
            <div class="options">
              <button
                v-for="name in CATEGORY_OPTIONS"
                :key="name"
                class="option"
                :class="{ active: form.interests.includes(name) }"
                type="button"
                :aria-pressed="form.interests.includes(name)"
                @click="toggleCategory(name)"
              >
                {{ name }}
              </button>
              <span class="meta counter num">
                已选 {{ form.interests.length }} / {{ MAX_CATEGORIES }}
              </span>
            </div>
          </div>
          <p class="meta section-hint">不选类别时，会使用你的问卷画像。</p>
        </div>

        <div class="card section">
          <button
            class="advanced-toggle"
            type="button"
            :aria-expanded="advancedOpen"
            @click="toggleAdvanced"
          >
            <span class="advanced-title">高级选项</span>
            <span class="meta advanced-summary">{{ advancedSummary }}</span>
            <span class="chevron" :class="{ 'chevron--open': advancedOpen }" aria-hidden="true">
              ⌄
            </span>
          </button>

          <div v-if="advancedOpen" class="advanced-body">
            <div class="field">
              <span class="field-label">住宿偏好</span>
              <div class="options">
                <button
                  v-for="option in LODGING_OPTIONS"
                  :key="option.value"
                  class="option"
                  :class="{ active: advanced.lodgingPreference === option.value }"
                  type="button"
                  :aria-pressed="advanced.lodgingPreference === option.value"
                  @click="setLodgingPreference(option.value)"
                >
                  {{ option.label }}
                  <span class="option-desc">{{ option.desc }}</span>
                </button>
              </div>
            </div>

            <div class="field">
              <span class="field-label">总预算</span>
              <div class="options">
                <el-input-number
                  v-model="advanced.budgetAmount"
                  class="budget-field"
                  :min="0"
                  :max="MAX_BUDGET_AMOUNT"
                  :step="500"
                  controls-position="right"
                  placeholder="不限"
                  aria-label="总预算金额"
                />
                <span class="meta">留空则按预算档位估算</span>
              </div>
            </div>

            <div class="field lodging-field">
              <span class="field-label">指定酒店</span>
              <div class="lodging-nights">
                <template v-if="isReuseLodging">
                  <p class="lodging-hint meta">
                    全程入住同一家；不选则由算法在预算内挑选。
                  </p>
                  <div v-if="nights" class="night-body single-lodging">
                    <el-select
                      v-model="advanced.lodgingSingle"
                      class="poi-select"
                      value-key="value"
                      filterable
                      remote
                      clearable
                      placeholder="搜索住宿点（全程同一家）"
                      :remote-method="searchLodging"
                      :loading="advanced.searchingLodging"
                    >
                      <el-option
                        v-for="option in advanced.lodgingOptions"
                        :key="option.value"
                        :label="option.label"
                        :value="option"
                      >
                        <span>{{ option.label }}</span>
                        <span class="option-meta">{{ option.meta }}</span>
                      </el-option>
                    </el-select>
                    <button
                      v-if="advanced.lodgingSingle"
                      type="button"
                      class="night-clear"
                      @click="advanced.lodgingSingle = null"
                    >
                      清除
                    </button>
                  </div>
                  <span v-else class="meta">未安排住宿晚数，无法指定酒店</span>
                </template>

                <template v-else>
                  <p class="lodging-hint meta">
                    按晚选择，不选则自动推荐；同一家酒店可以多晚重复选择。
                  </p>
                  <el-collapse
                    v-if="nights"
                    v-model="advanced.openLodgingNights"
                    class="night-collapse"
                  >
                  <el-collapse-item
                    v-for="index in nights"
                    :key="index"
                    :name="index - 1"
                    :class="{ 'night-item--picked': advanced.lodgingNights[index - 1] }"
                  >
                    <template #title>
                      <span class="night-title">
                        <span>第 {{ index }} 晚</span>
                        <span
                          v-if="advanced.lodgingNights[index - 1]"
                          class="night-picked"
                        >
                          {{ advanced.lodgingNights[index - 1].label }}
                        </span>
                        <span v-else class="night-auto">自动推荐</span>
                      </span>
                    </template>
                    <div class="night-body">
                      <el-select
                        v-model="advanced.lodgingNights[index - 1]"
                        class="poi-select"
                        value-key="value"
                        filterable
                        remote
                        clearable
                        placeholder="搜索住宿点（不选由算法推荐）"
                        :remote-method="searchLodging"
                        :loading="advanced.searchingLodging"
                      >
                        <el-option
                          v-for="option in advanced.lodgingOptions"
                          :key="option.value"
                          :label="option.label"
                          :value="option"
                        >
                          <span>{{ option.label }}</span>
                          <span class="option-meta">{{ option.meta }}</span>
                        </el-option>
                      </el-select>
                      <button
                        v-if="advanced.lodgingNights[index - 1]"
                        type="button"
                        class="night-clear"
                        @click="clearLodgingNight(index - 1)"
                      >
                        清除本晚
                      </button>
                    </div>
                  </el-collapse-item>
                  </el-collapse>
                  <span v-else class="meta">未安排住宿晚数，无法指定酒店</span>
                </template>
                <button
                  v-if="!isReuseLodging && selectedLodgingNights"
                  type="button"
                  class="night-clear-all"
                  @click="clearAllLodging"
                >
                  清空全部指定酒店
                </button>
              </div>
            </div>

            <div class="field">
              <span class="field-label">必去地点</span>
              <div class="lodging-nights">
                <p class="lodging-hint meta">
                  按天选择，每天最多 3 处；指定后锁定在当天，不选则由算法安排。
                </p>
                <el-collapse
                  v-if="form.days"
                  v-model="advanced.openMustDays"
                  class="night-collapse"
                >
                  <el-collapse-item
                    v-for="index in form.days"
                    :key="index"
                    :name="index - 1"
                    :class="{
                      'night-item--picked': advanced.mustVisitDays[index - 1]?.length,
                    }"
                  >
                    <template #title>
                      <span class="night-title">
                        <span>第 {{ index }} 天</span>
                        <span
                          v-if="advanced.mustVisitDays[index - 1]?.length"
                          class="night-picked"
                        >
                          {{ advanced.mustVisitDays[index - 1]
                            .map((item) => item.label).join('、') }}
                        </span>
                        <span v-else class="night-auto">算法安排</span>
                      </span>
                    </template>
                    <div class="night-body">
                      <el-select
                        v-model="advanced.mustVisitDays[index - 1]"
                        class="poi-select"
                        value-key="value"
                        multiple
                        filterable
                        remote
                        clearable
                        :multiple-limit="MAX_MUST_PER_DAY"
                        placeholder="搜索必去点（每天最多 3 个）"
                        :remote-method="searchMustPois"
                        :loading="advanced.searchingMust"
                      >
                        <el-option
                          v-for="option in advanced.mustOptions"
                          :key="option.value"
                          :label="option.label"
                          :value="option"
                        >
                          <span>{{ option.label }}</span>
                          <span class="option-meta">{{ option.meta }}</span>
                        </el-option>
                      </el-select>
                    </div>
                  </el-collapse-item>
                </el-collapse>
              </div>
            </div>

            <p class="meta section-hint">
              必去点排不下时会在结果中明确提示；指定某晚酒店会作为次日起点，未指定的晚由算法推荐。
            </p>
          </div>
        </div>

        <div class="card generate-bar">
          <div class="generate-info">
            <p class="h3">开始生成</p>
            <p class="meta">
              {{ form.useAlns ? 'ALNS 深度优化，约 3–8 秒' : '贪心快速生成，约 1 秒' }}；先生成预览，确认保存才写入「我的行程」；每次生成都会重新计算
            </p>
          </div>
          <div class="generate-actions">
            <button
              class="pill"
              :class="{ 'pill--soft': form.useAlns }"
              type="button"
              :aria-pressed="form.useAlns"
              @click="form.useAlns = !form.useAlns"
            >
              深度优化
            </button>
            <button class="btn btn--primary generate-btn" type="button" @click="generate">
              生成行程
            </button>
          </div>
        </div>
      </template>

      <!-- 生成中 -->
      <div v-else-if="view === 'loading'" class="card state-card">
        <span class="spinner" aria-hidden="true" />
        <p class="h3">正在规划你的行程…</p>
        <p class="meta">已用时 {{ elapsed }} 秒，通常需要 3–8 秒</p>
        <p class="meta state-hint">
          {{ form.useAlns ? '筛选候选 → 估算交通 → ALNS 优化 → 预览' : '筛选候选 → 估算交通 → 预览' }}
        </p>
      </div>

      <!-- 失败 -->
      <div v-else-if="view === 'error'" class="card state-card">
        <p class="h3">生成失败</p>
        <p class="meta state-error">{{ errorText }}</p>
        <p v-if="errorHint" class="meta state-hint">{{ errorHint }}</p>
        <div class="state-actions">
          <button class="btn btn--primary" type="button" @click="generate">重试</button>
          <button class="btn btn--ghost" type="button" @click="backToForm">返回修改</button>
        </div>
      </div>

      <!-- 结果 -->
      <div v-else-if="view === 'result'" ref="resultEl" class="result">
        <div class="card result-head">
          <div class="result-main">
            <div class="result-title">
              <span class="status" :class="{ 'status--warn': resultStatus.warn }">
                {{ resultStatus.text }}
              </span>
              <h2 class="title">{{ result.title }}</h2>
              <p class="meta">{{ resultMeta }}</p>
            </div>
            <div class="result-stats">
              <div class="stat">
                <span class="stat-value num">{{ money(totals.cost) }}</span>
                <span class="meta">预估花费</span>
              </div>
              <div class="stat">
                <span class="stat-value num">{{ totals.travel }} 分</span>
                <span class="meta">交通</span>
              </div>
              <div class="stat">
                <span class="stat-value num">{{ distanceText(totals.distance) }}</span>
                <span class="meta">距离</span>
              </div>
              <div class="stat">
                <span class="stat-value num">{{ totals.pois }}</span>
                <span class="meta">点位</span>
              </div>
            </div>
          </div>
          <div v-if="assumptions.length" class="result-assumptions">
            <span class="meta">默认假设</span>
            <span v-for="item in assumptions" :key="item" class="chip">{{ item }}</span>
          </div>
        </div>

        <ItineraryWeatherCard
          v-if="result.previewId || result.id"
          :itinerary-id="result.id || null"
          :preview-id="result.previewId || ''"
        />

        <div v-if="notices.length" class="notices">
          <p
            v-for="(notice, index) in notices"
            :key="index"
            class="notice"
            :class="`notice--${notice.type}`"
          >
            {{ notice.text }}
          </p>
        </div>

        <ItineraryMap :days="result.days" />

        <ItineraryTimeline :days="result.days" />

        <ItineraryExplanation
          v-if="result.previewId || result.id"
          :itinerary-id="result.id || null"
          :preview-id="result.previewId || ''"
          auto-load
        />

        <div class="result-actions">
          <div class="action-group">
            <button
              v-if="isPreview"
              class="btn btn--primary"
              type="button"
              :disabled="saving"
              @click="savePlan"
            >
              {{ saving ? '保存中…' : '保存行程' }}
            </button>
            <router-link v-else :to="`/itinerary/${result.id}`" class="btn btn--primary">
              查看详情
            </router-link>
            <button
              v-if="isPreview"
              class="btn btn--ghost"
              type="button"
              :disabled="generating"
              @click="generate"
            >
              重新生成
            </button>
            <button class="btn btn--ghost" type="button" @click="backToForm">
              {{ isPreview ? '返回修改' : '重新规划' }}
            </button>
          </div>
          <p class="meta num">
            生成耗时 {{ ((result.latencyMs || 0) / 1000).toFixed(1) }} 秒 · {{ result.algoVersion }}
          </p>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.plan-page {
  padding-top: var(--sp-6);
}

.sub {
  margin-top: var(--sp-2);
}

.plan-shell {
  max-width: 880px;
  margin: var(--sp-5) auto 0;
}

.assistant-card {
  max-width: 880px;
  margin: var(--sp-5) auto 0;
  padding: var(--sp-5) var(--sp-6);
  border-left: 3px solid var(--accent);
}

.assistant-head,
.assistant-reparse {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
}

.assistant-edit {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-3);
  margin-top: var(--sp-4);
}

.assistant-edit label {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--ink-2);
  font-size: 13px;
}

.assistant-edit select,
.assistant-reparse input {
  height: 34px;
  padding: 0 10px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--bg);
  color: var(--ink);
  font: inherit;
}

.assistant-edit--interests {
  flex-wrap: wrap;
  margin-top: var(--sp-2);
}
.assistant-edit--asks {
  display: grid;
  gap: var(--sp-2);
}
.assistant-ask {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
}

.assistant-warning {
  margin-top: var(--sp-2);
  color: var(--warn);
  font-size: 13px;
}

.assistant-reparse {
  justify-content: flex-start;
  margin-top: var(--sp-4);
}

.assistant-reparse input {
  flex: 1;
  min-width: 180px;
}

@media (max-width: 600px) {
  .assistant-card { padding: var(--sp-4); }
  .assistant-head { align-items: flex-start; }
}

/* 表单 */
.section {
  padding: var(--sp-6) var(--sp-7);
}

.section + .section {
  margin-top: var(--sp-4);
}

.section-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-3);
  margin-bottom: var(--sp-4);
}

.field {
  display: grid;
  grid-template-columns: 84px minmax(0, 1fr);
  gap: var(--sp-4);
  padding: var(--sp-3) 0;
  border-top: 1px solid var(--line);
}

.field:first-of-type {
  border-top: none;
  padding-top: 0;
}

.field-label {
  font-size: 12.5px;
  color: var(--ink-3);
  padding-top: 9px;
}

.options {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
}

.option {
  display: inline-flex;
  align-items: center;
  height: 34px;
  padding: 0 14px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  border: 1px solid transparent;
  font-size: 12.5px;
  color: var(--ink-1);
  transition: background-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease);
}

.option:hover {
  background: #eaeaea;
}

.option.active {
  background: var(--fill-dark);
  color: var(--ink-inverse);
}

.counter {
  margin-left: var(--sp-2);
}

.section-hint {
  margin-top: var(--sp-2);
}

/* 高级选项（TD-69）：默认收起，展开后再加载候选 */
.advanced-toggle {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  width: 100%;
  padding: 0;
  background: none;
  border: 0;
  cursor: pointer;
  text-align: left;
}

.advanced-title {
  font-size: 13px;
  font-weight: 500;
  color: var(--ink-1);
}

.advanced-summary {
  margin-left: auto;
  text-align: right;
}

.chevron {
  display: inline-block;
  font-size: 14px;
  line-height: 1;
  color: var(--ink-3);
  transition: transform var(--dur-fast) var(--ease);
}

.chevron--open {
  transform: rotate(180deg);
}

.advanced-body {
  margin-top: var(--sp-4);
  padding-top: var(--sp-2);
  border-top: 1px solid var(--line);
}

.budget-field {
  width: 180px;
}

.poi-select {
  width: 100%;
  max-width: 420px;
}

.option-meta {
  float: right;
  margin-left: var(--sp-4);
  color: var(--ink-3);
  font-size: 12px;
}

/* 按晚指定酒店：折叠面板每晚一项 */
.lodging-nights {
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
  width: 100%;
  min-width: 0;
}

.lodging-hint {
  margin: 0;
}

.night-collapse {
  width: 100%;
  max-width: 560px;
  border: 1px solid var(--line);
  border-radius: 10px;
  overflow: hidden;
  background: var(--surface);
}

.night-collapse :deep(.el-collapse-item__header) {
  height: 44px;
  padding: 0 var(--sp-3);
  border-bottom: 1px solid var(--line);
  background: transparent;
  transition: background-color var(--dur-fast) var(--ease);
}

.night-collapse :deep(.el-collapse-item__header:hover) {
  background: var(--surface-muted);
}

/* 已选晚整行高亮，避免右侧长短不一的标签 */
.night-item--picked :deep(.el-collapse-item__header),
.night-item--picked :deep(.el-collapse-item__header:hover) {
  background: var(--accent-soft);
}

.night-item--picked :deep(.el-collapse-item__arrow) {
  color: var(--accent-soft-ink);
}

.night-collapse :deep(.el-collapse-item:last-child .el-collapse-item__header) {
  border-bottom: none;
}

.night-collapse :deep(.el-collapse-item__wrap) {
  border-bottom: none;
}

.night-collapse :deep(.el-collapse-item__content) {
  padding: var(--sp-3);
}

.night-title {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  width: 100%;
  min-width: 0;
  padding-right: var(--sp-2);
  font-size: 13px;
  color: var(--ink-1);
}

.night-picked,
.night-auto {
  min-width: 0;
  max-width: 70%;
  overflow: hidden;
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.night-picked {
  color: var(--accent-soft-ink);
  font-weight: 500;
}

.night-auto {
  color: var(--ink-3);
}

.night-picked::before,
.night-auto::before {
  content: "·";
  margin-right: 6px;
  color: var(--ink-3);
  font-weight: 400;
}

.night-body {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
}

.night-body .poi-select {
  flex: 1;
  min-width: 220px;
}

.night-clear,
.night-clear-all {
  padding: 0;
  border: 0;
  background: none;
  color: var(--ink-3);
  font-size: 12px;
  cursor: pointer;
}

.night-clear:hover,
.night-clear-all:hover {
  color: var(--ink-1);
}

.night-clear-all {
  align-self: flex-start;
}

.stepper {
  display: inline-flex;
  align-items: center;
  height: 34px;
  padding: 0 4px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
}

.step-btn {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  font-size: 16px;
  line-height: 1;
  color: var(--ink-1);
  display: grid;
  place-items: center;
  transition: background-color var(--dur-fast) var(--ease);
}

.step-btn:hover:not(:disabled) {
  background: rgba(0, 0, 0, 0.06);
}

.step-btn:disabled {
  opacity: 0.35;
  cursor: default;
}

.step-value {
  min-width: 54px;
  text-align: center;
  font-size: 12.5px;
}

.date-field {
  width: 220px;
}

.title-field {
  width: 360px;
  max-width: 100%;
}

:deep(.el-input__wrapper) {
  height: 44px;
}

.generate-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-5);
  margin-top: var(--sp-4);
  padding: var(--sp-5) var(--sp-7);
}

.generate-info {
  min-width: 0;
}

.generate-info .meta {
  margin-top: 4px;
}

.generate-actions {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  flex: none;
}

.generate-btn {
  height: 44px;
  padding: 0 28px;
}

/* 生成中 / 失败 */
.state-card {
  display: grid;
  justify-items: center;
  gap: var(--sp-2);
  padding: 64px var(--sp-6);
  text-align: center;
}

.spinner {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  border: 2px solid var(--line-strong);
  border-top-color: var(--accent);
  animation: spin 0.9s linear infinite;
  margin-bottom: var(--sp-2);
}

.state-hint {
  margin-top: var(--sp-1);
}

.state-error {
  max-width: 520px;
  color: var(--ink-2);
}

.state-actions {
  display: flex;
  gap: var(--sp-3);
  margin-top: var(--sp-4);
}

/* 结果 */
.result {
  scroll-margin-top: calc(var(--nav-h) + 16px);
}

.result-head {
  padding: var(--sp-6) var(--sp-7);
}

.result-main {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-6);
}

.status {
  display: inline-block;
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

.result-title .title {
  margin-top: var(--sp-2);
}

.result-title .meta {
  margin-top: var(--sp-2);
}

.result-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(64px, auto));
  gap: var(--sp-5);
  flex: none;
}

.stat {
  display: grid;
  gap: 2px;
  text-align: right;
}

.stat-value {
  font-size: 17px;
  font-weight: 600;
  color: var(--ink-1);
}

.result-assumptions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-4);
}

.result-assumptions .chip {
  padding: 2px 8px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface-muted);
  color: var(--ink-2);
  font-size: 12px;
  line-height: 1.6;
}

.notices {
  display: grid;
  gap: var(--sp-2);
  margin: var(--sp-4) 0;
}

.notice {
  padding: 10px 14px;
  border-radius: var(--r-md);
  font-size: 12.5px;
  line-height: 1.6;
}

.notice--info {
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
}

.notice--warn {
  background: #fff4e5;
  color: #8a5300;
}

.result-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-4);
  margin-top: var(--sp-5);
}

.action-group {
  display: flex;
  gap: var(--sp-3);
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 900px) {
  .section {
    padding: var(--sp-5);
  }

  .generate-bar {
    flex-direction: column;
    align-items: stretch;
    padding: var(--sp-5);
  }

  .generate-actions {
    justify-content: space-between;
  }

  .result-head {
    padding: var(--sp-5);
  }

  .result-main {
    flex-direction: column;
    align-items: stretch;
    gap: var(--sp-4);
  }

  .result-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--sp-4);
  }

  .stat {
    text-align: left;
  }
}

@media (max-width: 620px) {
  .field {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--sp-2);
  }

  .field-label {
    padding-top: 0;
  }

  .date-field {
    width: 100%;
  }

  .result-actions {
    flex-direction: column;
    align-items: stretch;
  }

  .result-actions .btn {
    width: 100%;
  }

  .action-group {
    flex-direction: column;
  }
}
</style>
