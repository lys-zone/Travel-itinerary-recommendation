<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'

const props = defineProps({
  days: { type: Array, default: () => [] },
  /** 行程详情页开启替换/必去操作；分享页与预览保持只读 */
  editable: { type: Boolean, default: false },
  /** 编辑模式：拖拽排序、删除、停留时长与添加点位 */
  editing: { type: Boolean, default: false },
  /** 当天计划结束时间（HH:mm），用于超时提示，空表示不校验 */
  dayEnd: { type: String, default: '' },
  /** 当前天数，用于「添加一天」按钮的上限判断 */
  dayCount: { type: Number, default: 0 },
})

const emit = defineEmits(['replace', 'lock', 'reorder', 'remove', 'stay', 'add', 'add-day', 'remove-day', 'insert-day', 'clear-day', 'move', 'travel-mode', 'add-after', 'lodging-time'])

/** 当前拖拽中的条目，仅支持同一天内排序；移动端不做拖拽 */
const drag = ref(null)
const dragOverId = ref(null)
const STAY_OPTIONS = [30, 60, 90, 120, 150, 180]

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']
const MODE_LABELS = {
  walk: '步行',
  cycling: '骑行',
  driving: '打车',
  transit: '公交地铁',
  self_drive: '自驾',
}

function parseDate(value) {
  if (!value) return null
  const text = String(value)
  const date = new Date(text.length === 10 ? `${text}T00:00:00` : text)
  return Number.isNaN(date.getTime()) ? null : date
}

function dateText(value) {
  const date = parseDate(value)
  return date ? `${date.getMonth() + 1} 月 ${date.getDate()} 日` : ''
}

function weekdayText(value) {
  const date = parseDate(value)
  return date ? WEEKDAYS[date.getDay()] : ''
}

function distanceText(meters) {
  const value = Number(meters) || 0
  if (value <= 0) return ''
  return value >= 1000 ? `${(value / 1000).toFixed(1)} km` : `${Math.round(value)} m`
}

function money(value) {
  const amount = Number(value) || 0
  return amount > 0 ? `¥${Math.round(amount)}` : ''
}

function modeText(mode) {
  return MODE_LABELS[mode] || '车程'
}

function itemName(item) {
  return item.poiName || item.name || '未命名地点'
}

/** 40px 方块文字：餐 / 宿 / 类别首字，不占图片位（TD-57 暂不做封面） */
function blockText(item) {
  if (item.itemType === 'meal') return '餐'
  if (item.itemType === 'lodging') return '宿'
  return (item.categoryL1 || '景').slice(0, 1)
}

function itemMeta(item) {
  const parts = []
  const category = item.categoryL2 || item.categoryL1
  if (category) parts.push(category)
  if (item.itemType === 'lodging') parts.push('当晚住宿')
  else if (Number(item.stayMinutes) > 0) parts.push(`停留 ${item.stayMinutes} 分钟`)
  const cost = money(item.costEstimate)
  if (cost) parts.push(cost)
  return parts.join(' · ')
}

function hasLeg(item) {
  return Number(item.travelMinutes) > 0 || Number(item.travelDistanceM) > 0
}

function canMove(item) {
  return props.editable && props.editing && item.itemType !== 'lodging' && item.id
}

function movableIds(day) {
  return day.items.filter((item) => item.itemType !== 'lodging').map((item) => item.id)
}

/** 上移/下移：移动端没有原生拖拽时用按钮排序，边界位置禁用 */
function canMoveBy(day, item, offset) {
  if (!canMove(item)) return false
  const ids = movableIds(day)
  const index = ids.indexOf(item.id)
  return index >= 0 && index + offset >= 0 && index + offset < ids.length
}

function moveItem(day, item, offset) {
  if (!canMoveBy(day, item, offset)) return
  const ids = movableIds(day)
  const from = ids.indexOf(item.id)
  ids.splice(from, 1)
  ids.splice(from + offset, 0, item.id)
  emit('reorder', { dayIndex: day.dayIndex, itemIds: ids })
}

function onDragStart(day, item, event) {
  if (!canMove(item)) return
  drag.value = { dayIndex: day.dayIndex, id: item.id }
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move'
    event.dataTransfer.setData('text/plain', String(item.id))
  }
}

function onDragOver(day, item) {
  if (!drag.value || drag.value.dayIndex !== day.dayIndex) return
  dragOverId.value = item.id
}

function onDrop(day, item) {
  const source = drag.value
  drag.value = null
  dragOverId.value = null
  if (!source || source.dayIndex !== day.dayIndex || source.id === item.id) return
  const ids = movableIds(day)
  const from = ids.indexOf(source.id)
  const to = ids.indexOf(item.id)
  if (from < 0 || to < 0) return
  ids.splice(from, 1)
  ids.splice(to, 0, source.id)
  emit('reorder', { dayIndex: day.dayIndex, itemIds: ids })
}

function onDragEnd() {
  drag.value = null
  dragOverId.value = null
}

function onStayChange(item, event) {
  const minutes = Number(event.target.value)
  if (!minutes || minutes === item.stayMinutes) return
  emit('stay', { item, minutes })
}

/** 当前停留值不在预设档位时补进去，避免下拉框显示错位 */
function stayOptions(item) {
  const minutes = Number(item.stayMinutes) || 90
  return STAY_OPTIONS.includes(minutes)
    ? STAY_OPTIONS
    : [...STAY_OPTIONS, minutes].sort((a, b) => a - b)
}

/** 当天最后离开时间超过计划结束时间（含跨零点）时给出软提示，不阻止编辑 */
function overrunText(day) {
  if (!props.dayEnd || !day.items?.length) return ''
  const last = [...day.items].reverse().find((item) => item.leaveTime)
  if (!last) return ''
  const leave = String(last.leaveTime)
  const arrive = String(last.arriveTime || '')
  if ((arrive && leave < arrive) || leave > props.dayEnd) {
    return `当天结束时间 ${leave}，已超出计划 ${props.dayEnd}`
  }
  return ''
}

function legText(item) {
  const parts = []
  if (Number(item.travelMinutes) > 0) {
    parts.push(`${modeText(item.travelMode)} ${item.travelMinutes} 分钟`)
  } else {
    parts.push(modeText(item.travelMode))
  }
  const distance = distanceText(item.travelDistanceM)
  if (distance) parts.push(distance)
  const cost = money(item.travelCost)
  if (cost) parts.push(cost)
  return parts.join(' · ')
}

const normalizedDays = computed(() =>
  (props.days || []).map((day) => ({
    key: `${day.dayIndex}-${day.date}`,
    dayIndex: day.dayIndex,
    dateText: dateText(day.date),
    weekday: weekdayText(day.date),
    items: day.items || [],
    travelMinutes: Number(day.travelMinutes) || 0,
    distanceText: distanceText(day.distanceM),
    costText: money(day.cost),
  })),
)

const lastDayIndex = computed(() => {
  const days = props.days || []
  return days.length ? days[days.length - 1].dayIndex : 0
})

function isLodging(item) {
  return item.itemType === 'lodging'
}

/** 当天只有住宿、没有景点或餐饮 */
function onlyLodging(day) {
  const items = day.items || []
  return items.length > 0 && items.every(isLodging)
}

/** 当天可清空的景点/餐饮数量 */
function nonLodgingCount(day) {
  return (day.items || []).filter((item) => !isLodging(item)).length
}

/** 除当前天外的其他天，用于跨天移动 */
function otherDays(currentDayIndex) {
  return (props.days || []).filter((day) => day.dayIndex !== currentDayIndex)
}

function onMoveDayChange(day, item, event) {
  const value = Number(event.target.value)
  event.target.value = ''
  if (!value || value === day.dayIndex) return
  emit('move', { item, fromDay: day.dayIndex, toDay: value })
}

/** 收起「更多」菜单 */
function closeMore(event) {
  const details = event?.currentTarget?.closest?.('details')
  if (details) details.removeAttribute('open')
}

function emitAddAfter(event, day, item) {
  emit('add-after', { dayIndex: day.dayIndex, itemId: item.id })
  closeMore(event)
}

function emitReplace(event, item) {
  emit('replace', item)
  closeMore(event)
}

function onMoreMoveChange(day, item, event) {
  onMoveDayChange(day, item, event)
  closeMore(event)
}

/** 数据刷新（含撤销）后收起所有展开的「更多」菜单 */
function closeAllMore() {
  document.querySelectorAll('.timeline .stop-more[open]').forEach((node) => {
    node.removeAttribute('open')
  })
}

function onMoreTravelChange(item, event) {
  onTravelModeChange(item, event)
  closeMore(event)
}

/** 同一时间只保留一个展开的「更多」；空间不足时向上展开 */
function onMoreToggle(event) {
  const details = event.target
  if (!details?.open) return
  document.querySelectorAll('.timeline .stop-more[open]').forEach((node) => {
    if (node !== details) node.removeAttribute('open')
  })
  const menu = details.querySelector('.stop-more-menu')
  if (!menu) return
  menu.classList.remove('stop-more-menu--up')
  const rect = menu.getBoundingClientRect()
  if (rect.bottom > window.innerHeight - 8 && rect.top > window.innerHeight - rect.bottom) {
    menu.classList.add('stop-more-menu--up')
  }
}

/** 点击「更多」以外的区域时收起菜单 */
function onDocumentClick(event) {
  if (event.target?.closest?.('.stop-more')) return
  closeAllMore()
}

watch(() => props.days, () => closeAllMore())

function onTravelModeChange(item, event) {
  const mode = event.target.value
  event.target.value = MODE_LABELS[item.travelMode] ? item.travelMode : ''
  if (!mode || mode === item.travelMode) return
  emit('travel-mode', { item, mode })
}

function onLodgingTimeChange(item, event) {
  const time = event.target.value
  if (!time) return
  emit('lodging-time', { item, time })
}

const lastDayItemCount = computed(() => {
  const days = props.days || []
  return days.length ? (days[days.length - 1].items || []).filter((item) => !isLodging(item)).length : 0
})

/** 最后一天没有景点/餐饮（空天或只剩住宿）且至少两天时可删除 */
const canRemoveLastDay = computed(() => (props.days || []).length > 1 && lastDayItemCount.value === 0)

/** 移动端长按拖拽：touchDrag 记录正在拖动的条目，touchOrder 保存本地预览顺序 */
const touchDrag = ref(null)
const touchOrder = ref([])
let touchPressTimer = null
let touchPressPoint = null
let touchStartOrder = ''

function displayItems(day) {
  if (!touchDrag.value || touchDrag.value.dayIndex !== day.dayIndex) return day.items
  const rank = new Map(touchOrder.value.map((id, i) => [id, i]))
  return [...day.items].sort((a, b) => {
    const ai = rank.has(a.id) ? rank.get(a.id) : Number.MAX_SAFE_INTEGER
    const bi = rank.has(b.id) ? rank.get(b.id) : Number.MAX_SAFE_INTEGER
    return ai - bi
  })
}

function onPressStart(day, item, event) {
  if (!props.editable || !props.editing) return
  if (event.pointerType !== 'touch' || item.itemType === 'lodging') return
  clearTouchPress()
  touchPressPoint = { x: event.clientX, y: event.clientY }
  touchPressTimer = setTimeout(() => {
    touchPressTimer = null
    const items = (props.days || []).find((row) => row.dayIndex === day.dayIndex)?.items || []
    touchOrder.value = items
      .filter((row) => row.itemType !== 'lodging' && row.id != null)
      .map((row) => row.id)
    touchStartOrder = touchOrder.value.join(',')
    touchDrag.value = { dayIndex: day.dayIndex, itemId: item.id }
    if (navigator.vibrate) navigator.vibrate(10)
  }, 350)
}

function onPressMove(event) {
  if (touchPressTimer && touchPressPoint) {
    if (Math.abs(event.clientX - touchPressPoint.x) > 8
        || Math.abs(event.clientY - touchPressPoint.y) > 8) {
      clearTouchPress()
    }
  }
  if (!touchDrag.value) return
  event.preventDefault()
  const row = document.elementFromPoint(event.clientX, event.clientY)?.closest('[data-item-id]')
  if (!row) return
  if (Number(row.getAttribute('data-day-index')) !== touchDrag.value.dayIndex) return
  const targetId = Number(row.getAttribute('data-item-id'))
  if (!targetId || targetId === touchDrag.value.itemId) return
  const ids = [...touchOrder.value]
  const from = ids.indexOf(touchDrag.value.itemId)
  const to = ids.indexOf(targetId)
  if (from < 0 || to < 0 || from === to) return
  ids.splice(from, 1)
  ids.splice(to, 0, touchDrag.value.itemId)
  touchOrder.value = ids
}

function onPressEnd() {
  clearTouchPress()
  if (!touchDrag.value) return
  const dayIndex = touchDrag.value.dayIndex
  const itemIds = [...touchOrder.value]
  const changed = itemIds.join(',') !== touchStartOrder
  touchDrag.value = null
  touchOrder.value = []
  touchStartOrder = ''
  if (changed) emit('reorder', { dayIndex, itemIds })
}

function clearTouchPress() {
  if (touchPressTimer) {
    clearTimeout(touchPressTimer)
    touchPressTimer = null
  }
  touchPressPoint = null
}

onMounted(() => {
  window.addEventListener('pointermove', onPressMove, { passive: false })
  window.addEventListener('pointerup', onPressEnd)
  window.addEventListener('pointercancel', onPressEnd)
  document.addEventListener('click', onDocumentClick)
})

onBeforeUnmount(() => {
  window.removeEventListener('pointermove', onPressMove)
  window.removeEventListener('pointerup', onPressEnd)
  window.removeEventListener('pointercancel', onPressEnd)
  document.removeEventListener('click', onDocumentClick)
  clearTouchPress()
})
</script>

<template>
  <div class="timeline">
    <section v-for="day in normalizedDays" :key="day.key" class="day">
      <header class="day-head">
        <div>
          <p class="day-title">第 {{ day.dayIndex }} 天</p>
          <p class="meta">{{ day.dateText }} {{ day.weekday }}</p>
        </div>
        <div class="day-stats meta num">
          <span v-if="day.travelMinutes">交通 {{ day.travelMinutes }} 分钟</span>
          <span v-if="day.distanceText">{{ day.distanceText }}</span>
          <span v-if="day.costText">{{ day.costText }}</span>
        </div>
      </header>

      <p v-if="overrunText(day)" class="day-warn">{{ overrunText(day) }}</p>

      <div
        v-if="day.items.length"
        class="stops"
        :style="touchDrag && touchDrag.dayIndex === day.dayIndex ? { touchAction: 'none' } : null"
      >
        <div v-for="(item, index) in displayItems(day)" :key="`${day.key}-${item.id ?? index}`" class="stop"
          :class="{ 'stop--dragging': drag?.id === item.id || touchDrag?.itemId === item.id, 'stop--over': dragOverId === item.id }"
          :data-item-id="item.id"
          :data-day-index="day.dayIndex"
          :draggable="canMove(item)"
          @pointerdown="onPressStart(day, item, $event)"
          @dragstart="onDragStart(day, item, $event)"
          @dragover.prevent="onDragOver(day, item)"
          @drop.prevent="onDrop(day, item)"
          @dragend="onDragEnd"
        >
          <div class="stop-time num">
            <span v-if="canMove(item)" class="drag-handle" title="拖动排序" aria-hidden="true">⋮⋮</span>
            <span>{{ item.arriveTime || '--:--' }}</span>
            <span
              v-if="item.leaveTime && item.leaveTime !== item.arriveTime"
              class="leave"
            >
              {{ item.leaveTime }}
            </span>
          </div>

          <div class="stop-body">
            <div v-if="hasLeg(item)" class="leg">
              <span class="leg-icon" aria-hidden="true">↕</span>
              <span>{{ legText(item) }}</span>
            </div>

            <component
              :is="item.poiId ? 'router-link' : 'div'"
              :to="item.poiId ? `/poi/${item.poiId}` : null"
              :target="item.poiId ? '_blank' : null"
              :rel="item.poiId ? 'noopener' : null"
              class="stop-main"
            >
              <span class="stop-thumb" :class="`stop-thumb--${item.itemType || 'visit'}`">
                {{ blockText(item) }}
              </span>
              <span class="stop-text">
                <span class="stop-name">
                  <span v-if="item.mustVisit" class="must">必去</span>
                  {{ itemName(item) }}
                </span>
                <span v-if="itemMeta(item) || props.editable" class="stop-meta">
                  {{ itemMeta(item) }}
                </span>
              </span>
            </component>

            <div v-if="props.editable && props.editing" class="stop-actions">
              <template v-if="item.itemType !== 'lodging'">
              <button
                type="button"
                class="mini mini--move"
                :disabled="!canMoveBy(day, item, -1)"
                aria-label="上移"
                title="上移"
                @click="moveItem(day, item, -1)"
              >↑</button>
              <button
                type="button"
                class="mini mini--move"
                :disabled="!canMoveBy(day, item, 1)"
                aria-label="下移"
                title="下移"
                @click="moveItem(day, item, 1)"
              >↓</button>
              <select
                class="stay-select"
                :value="Number(item.stayMinutes) || 90"
                aria-label="停留时长"
                @change="onStayChange(item, $event)"
              >
                <option v-for="minutes in stayOptions(item)" :key="minutes" :value="minutes">
                  停留 {{ minutes }} 分
                </option>
              </select>
              <details class="stop-more" @toggle="onMoreToggle">
                <summary class="mini">更多</summary>
                <div class="stop-more-menu">
                  <button type="button" @click="emitAddAfter($event, day, item)">+ 在此后加点</button>
                  <button type="button" @click="emitReplace($event, item)">替换</button>
                  <label v-if="props.days.length > 1" class="stop-more-move">
                    移到
                    <select :value="''" @change="onMoreMoveChange(day, item, $event)">
                      <option value="" disabled>选择天</option>
                      <option
                        v-for="target in otherDays(day.dayIndex)"
                        :key="target.dayIndex"
                        :value="target.dayIndex"
                      >
                        第 {{ target.dayIndex }} 天
                      </option>
                    </select>
                  </label>
                  <label v-if="hasLeg(item)" class="stop-more-move">
                    交通
                    <select
                      :value="MODE_LABELS[item.travelMode] ? item.travelMode : ''"
                      aria-label="交通方式"
                      @change="onMoreTravelChange(item, $event)"
                    >
                      <option value="" disabled>方式</option>
                      <option value="walk">步行</option>
                      <option value="cycling">骑行</option>
                      <option value="driving">打车</option>
                      <option value="transit">公交地铁</option>
                      <option value="self_drive">自驾</option>
                    </select>
                  </label>
                </div>
              </details>
              <button type="button" class="mini" @click="$emit('lock', item)">
                {{ item.mustVisit ? '取消必去' : '设为必去' }}
              </button>
              <button type="button" class="mini mini--danger" @click="$emit('remove', item)">移除</button>
              </template>
              <template v-else>
                <label class="lodging-time">
                  入住
                  <input
                    type="time"
                    :value="(item.arriveTime || '').slice(0, 5)"
                    @change="onLodgingTimeChange(item, $event)"
                  />
                </label>
                <button type="button" class="mini" @click="$emit('replace', item)">换酒店</button>
              </template>
            </div>
          </div>
        </div>
      </div>

      <div v-else class="empty-day-row">
        <p class="meta empty-day">当天未安排站点，可自由活动</p>
        <button
          v-if="props.editable && props.editing && props.days.length > 1 && day.dayIndex !== lastDayIndex"
          type="button"
          class="mini mini--danger"
          @click="$emit('remove-day', day.dayIndex)"
        >
          删除这天
        </button>
      </div>

      <div v-if="props.editable && props.editing" class="day-actions">
        <button type="button" class="add-stop" @click="$emit('add', day.dayIndex)">
          + 添加点位
        </button>
        <button
          v-if="day.dayIndex < props.dayCount"
          type="button"
          class="add-stop"
          @click="$emit('insert-day', day.dayIndex)"
        >
          + 在此后插入一天
        </button>
        <button
          v-if="props.days.length > 1 && day.dayIndex !== lastDayIndex"
          type="button"
          class="mini mini--danger"
          @click="$emit('remove-day', day.dayIndex)"
        >
          删除这天
        </button>
        <button
          v-if="nonLodgingCount(day) > 0"
          type="button"
          class="mini mini--danger"
          @click="$emit('clear-day', day.dayIndex)"
        >
          清空当天
        </button>
      </div>
    </section>

    <div v-if="props.editable && props.editing" class="day-structure">
      <button
        type="button"
        class="add-day"
        :disabled="props.dayCount >= 15"
        @click="$emit('add-day')"
      >
        {{ props.dayCount >= 15 ? '已达 15 天上限' : '+ 添加一天' }}
      </button>
      <button
        v-if="props.days.length > 1"
        type="button"
        class="remove-day"
        title="删除最后一天"
        @click="$emit('remove-day', lastDayIndex)"
      >
        删除最后一天
      </button>
    </div>
  </div>
</template>

<style scoped>
.day {
  background: var(--surface);
  border-radius: var(--r-card);
  box-shadow: var(--shadow-1);
  padding: var(--sp-5) var(--sp-6);
}

.day + .day {
  margin-top: var(--sp-4);
}

.day-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-4);
  padding-bottom: var(--sp-3);
  border-bottom: 1px solid var(--line);
}

.day-title {
  font-size: var(--fs-h3);
  line-height: var(--lh-h3);
  letter-spacing: var(--ls-h3);
  font-weight: 600;
}

.day-stats {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: var(--sp-3);
}

.stops {
  padding-top: var(--sp-3);
}

.day-warn {
  margin-top: var(--sp-2);
  padding: 6px 10px;
  border-radius: 8px;
  background: rgba(230, 145, 56, 0.12);
  color: #a86412;
  font-size: 11.5px;
  line-height: 1.5;
}

.stop {
  display: grid;
  grid-template-columns: 38px minmax(0, 1fr);
  gap: var(--sp-3);
}

.stop + .stop {
  margin-top: 4px;
}

.stop-time {
  padding-top: 6px;
  text-align: right;
  font-size: 11px;
  line-height: 1.4;
  color: var(--ink-2);
}

.stop-time .leave {
  display: block;
  font-size: 10px;
  color: var(--ink-3);
}

.stop-body {
  min-width: 0;
}

.leg {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 0;
  font-size: 11px;
  color: var(--ink-3);
}

.leg-icon {
  color: var(--ink-3);
}

.leg-mode {
  margin-left: auto;
  padding: 2px 6px;
  border: 1px solid var(--line);
  border-radius: 6px;
  background: var(--surface);
  color: var(--ink-2);
  font-size: 11px;
}

.lodging-time {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--ink-3);
}

.lodging-time input {
  padding: 2px 4px;
  border: 1px solid var(--line);
  border-radius: 6px;
  background: var(--surface);
  color: var(--ink-2);
  font-size: 11px;
}

.stop-main {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  min-width: 0;
  padding: 4px 0;
}

.stop-thumb {
  width: 40px;
  height: 40px;
  border-radius: 9px;
  background: var(--surface-muted);
  color: var(--ink-3);
  font-size: 12px;
  display: grid;
  place-items: center;
  flex: none;
}

.stop-thumb--meal {
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
}

.stop-text {
  display: grid;
  gap: 2px;
  min-width: 0;
}

.stop-name {
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.5;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  transition: color var(--dur-fast) var(--ease);
}

a.stop-main:hover .stop-name {
  color: var(--accent);
}

.must {
  display: inline-block;
  margin-right: 6px;
  padding: 0 6px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-size: 10px;
  line-height: 16px;
  vertical-align: 1px;
}

.stop-meta {
  font-size: 11px;
  line-height: 1.5;
  color: var(--ink-3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.stop-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  padding: 0 0 6px 52px;
}

.stay-select {
  height: 24px;
  padding: 0 6px;
  border: 1px solid var(--line-strong);
  border-radius: var(--r-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: 11px;
}

.drag-handle {
  display: block;
  margin-bottom: 2px;
  color: var(--ink-3);
  font-size: 10px;
  letter-spacing: -1px;
  cursor: grab;
  user-select: none;
}

.stop--dragging {
  opacity: 0.45;
}

.stop--over {
  box-shadow: inset 0 2px 0 var(--accent);
}

.add-stop {
  margin-top: var(--sp-3);
  padding: 5px 12px;
  border: 1px dashed var(--line-strong);
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--ink-2);
  font-size: 11.5px;
}

.add-stop:hover {
  color: var(--accent);
  border-color: var(--accent);
}

.day-structure {
  display: flex;
  gap: var(--sp-2);
  margin-top: var(--sp-3);
}

.add-day {
  flex: 1;
  padding: 9px 12px;
  border: 1px dashed var(--line-strong);
  border-radius: var(--r-card);
  background: transparent;
  color: var(--ink-2);
  font-size: 12px;
}

.add-day:hover:not(:disabled) {
  color: var(--accent);
  border-color: var(--accent);
}

.add-day:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.remove-day {
  padding: 9px 12px;
  border: 1px dashed var(--line-strong);
  border-radius: var(--r-card);
  background: transparent;
  color: var(--ink-3);
  font-size: 12px;
}

.remove-day:hover:not(:disabled) {
  color: #c0392b;
  border-color: #c0392b;
}

.remove-day:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.mini--danger {
  color: #c0392b;
}

.mini {
  padding: 2px 10px;
  border: 1px solid var(--line-strong);
  border-radius: var(--r-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: 11px;
  line-height: 18px;
  transition: color var(--dur-fast) var(--ease), border-color var(--dur-fast) var(--ease);
}

.mini:hover {
  color: var(--accent);
  border-color: var(--accent);
}

.mini--move {
  padding: 2px 7px;
  line-height: 16px;
}

.mini:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

.mini:disabled:hover {
  color: var(--ink-2);
  border-color: var(--line-strong);
}

/* 低频操作收进「更多」，避免每条点位铺满按钮 */
.stop-more {
  position: relative;
}

.stop-more > summary {
  list-style: none;
  cursor: pointer;
  user-select: none;
}

.stop-more > summary::-webkit-details-marker {
  display: none;
}

.stop-more[open] > summary {
  color: var(--accent);
  border-color: var(--accent);
}

.stop-more-menu {
  position: absolute;
  top: calc(100% + 4px);
  right: 0;
  z-index: 30;
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 156px;
  padding: 4px;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  background: var(--surface);
  box-shadow: 0 8px 24px rgba(20, 30, 40, 0.12);
}

/* 作者样式会覆盖浏览器对 details 关闭态的隐藏，需显式收起 */
.stop-more:not([open]) > .stop-more-menu {
  display: none;
}

.stop-more-menu--up {
  top: auto;
  bottom: calc(100% + 4px);
}

.stop-more-menu button {
  padding: 7px 10px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--ink-1);
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.stop-more-menu button:hover {
  background: var(--surface-muted);
  color: var(--accent);
}

.stop-more-move {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 5px 10px;
  color: var(--ink-2);
  font-size: 12px;
}

.stop-more-move select {
  height: 24px;
  padding: 0 6px;
  border: 1px solid var(--line-strong);
  border-radius: var(--r-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: 11px;
}

.empty-day-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
}

.empty-day {
  padding-top: var(--sp-4);
}

.day-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2);
}

@media (max-width: 620px) {
  .day {
    padding: var(--sp-4);
  }

  .day-head {
    align-items: flex-start;
    flex-direction: column;
    gap: var(--sp-2);
  }

  .day-stats {
    justify-content: flex-start;
  }

  /* 移动端不支持原生拖拽，改用上移/下移按钮，隐藏无效的拖拽手柄 */
  .drag-handle {
    display: none;
  }

  .day-structure {
    flex-direction: column;
  }
}
</style>
