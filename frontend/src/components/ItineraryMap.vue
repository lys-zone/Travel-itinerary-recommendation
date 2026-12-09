<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { amapEnabled, fetchRoutePath, loadAmap } from '@/utils/amap'

const props = defineProps({
  days: { type: Array, default: () => [] },
})

// 与设计规范的主色保持同一支色板，避免地图线条和页面割裂
const DAY_COLORS = [
  '#0071e3',
  '#e8590c',
  '#2f9e44',
  '#7048e8',
  '#0c8599',
  '#c2255c',
  '#f08c00',
  '#495057',
]

const mapEl = ref(null)
const status = ref('loading')
const activeDay = ref(0)

const MARKER_SIZE = 26
const MARKER_GAP = 2

let map = null
let AMapApi = null
let infoWindow = null
let generation = 0
let destroyed = false
/** 用户是否手动拖拽/缩放过；动过就不再自动适配视野，避免抢操作 */
let userMoved = false
let markMoved = null
let resolveTimer = null
let markerEntries = []
const overlaysByDay = new Map()

const dayGroups = computed(() => {
  const out = []
  ;(props.days || []).forEach((day, index) => {
    const stops = []
    ;(day.items || []).forEach((item) => {
      const lng = Number(item.lng)
      const lat = Number(item.lat)
      if (!Number.isFinite(lng) || !Number.isFinite(lat) || !lng || !lat) return
      stops.push({
        item,
        name: item.poiName || item.name || '未命名地点',
        lng,
        lat,
        seq: stops.length + 1,
        isLodging: item.itemType === 'lodging',
        mustVisit: Boolean(item.mustVisit),
      })
    })
    if (!stops.length) return
    out.push({
      dayIndex: day.dayIndex ?? index + 1,
      color: DAY_COLORS[index % DAY_COLORS.length],
      stops,
    })
  })
  return out
})

const stopTotal = computed(() =>
  dayGroups.value.reduce((total, day) => total + day.stops.length, 0),
)
const canShow = computed(() => amapEnabled() && stopTotal.value > 0)

const summaryText = computed(() => {
  if (!canShow.value) return ''
  return `${dayGroups.value.length} 天 · ${stopTotal.value} 个站点`
})

const footText = computed(() => {
  if (status.value === 'error') return '地图暂不可用，可在下方时间线查看完整行程'
  if (status.value === 'loading') return '地图加载中…'
  return '按天着色，点击标记查看站点；路线为步行/驾车估算，仅供参考'
})

function escapeHtml(text) {
  return String(text || '').replace(/[&<>"']/g, (ch) => {
    const map = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }
    return map[ch]
  })
}

function markerContent(stop, color) {
  if (stop.isLodging) {
    return `<div style="position:relative;width:26px;height:26px;border-radius:8px;background:#1d1d1f;color:#fff;font:600 11px/26px -apple-system,BlinkMacSystemFont,'PingFang SC',sans-serif;text-align:center;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,.28)">宿</div>`
  }
  const badge = stop.mustVisit
    ? `<span style="position:absolute;top:-6px;right:-6px;width:12px;height:12px;border-radius:50%;background:#0071e3;color:#fff;font:600 8px/12px -apple-system,sans-serif;text-align:center;border:1px solid #fff">★</span>`
    : ''
  return `<div style="position:relative;width:26px;height:26px;border-radius:50%;background:${color};color:#fff;font:600 12px/26px -apple-system,BlinkMacSystemFont,'PingFang SC',sans-serif;text-align:center;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,.28)">${stop.seq}${badge}</div>`
}

function infoContent(stop, color) {
  const meta = []
  if (stop.isLodging) meta.push('当晚住宿')
  else if (Number(stop.item.stayMinutes) > 0) meta.push(`停留 ${stop.item.stayMinutes} 分钟`)
  const arrive = stop.item.arriveTime
  const leave = stop.item.leaveTime
  if (arrive) meta.push(leave && leave !== arrive ? `${arrive}–${leave}` : arrive)
  return `<div style="min-width:150px;padding:2px 2px 4px;font:12px/1.6 -apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;color:#1d1d1f">
    <p style="margin:0 0 2px;font-weight:600;font-size:13px"><span style="display:inline-block;width:6px;height:6px;border-radius:50%;background:${color};margin-right:6px;vertical-align:1px"></span>${escapeHtml(stop.name)}</p>
    ${meta.length ? `<p style="margin:0;color:#86868b">${escapeHtml(meta.join(' · '))}</p>` : ''}
  </div>`
}

/**
 * 站点相距几十米时标记会叠在一起，把重叠的标记沿小圆环错开。
 * 只在当前可见的站点之间做避让，偏移量控制在 1~2 个标记宽度内，不脱离原位置太远。
 */
function resolveMarkerOverlaps() {
  if (!map || !AMapApi || status.value !== 'ready') return
  const showAll = activeDay.value === 0
  const entries = markerEntries.filter(
    (entry) => showAll || entry.dayIndex === activeDay.value,
  )
  const step = MARKER_SIZE + MARKER_GAP
  const candidates = [[0, 0]]
  for (const radius of [step, Math.round(step * 1.45), Math.round(step * 1.9)]) {
    for (let i = 0; i < 8; i += 1) {
      const angle = (Math.PI / 4) * i
      candidates.push([Math.round(Math.cos(angle) * radius), Math.round(Math.sin(angle) * radius)])
    }
  }

  entries.forEach((entry) => entry.marker.setOffset(new AMapApi.Pixel(-13, -13)))

  const placed = []
  entries.forEach((entry) => {
    let point
    try {
      point = map.lngLatToContainer([entry.stop.lng, entry.stop.lat])
    } catch {
      return
    }
    if (!point) return
    const baseX = point.x - MARKER_SIZE / 2
    const baseY = point.y - MARKER_SIZE / 2

    let best = candidates[0]
    let bestScore = -Infinity
    for (const candidate of candidates) {
      const x = baseX + candidate[0]
      const y = baseY + candidate[1]
      const distance = placed.length
        ? Math.min(...placed.map((p) => Math.hypot(p.x - x, p.y - y)))
        : Infinity
      if (distance >= step) {
        best = candidate
        break
      }
      if (distance > bestScore) {
        bestScore = distance
        best = candidate
      }
    }
    placed.push({ x: baseX + best[0], y: baseY + best[1] })
    entry.marker.setOffset(new AMapApi.Pixel(-13 + best[0], -13 + best[1]))
  })
}

function scheduleResolve() {
  clearTimeout(resolveTimer)
  resolveTimer = setTimeout(resolveMarkerOverlaps, 120)
}

function destroyMap() {
  overlaysByDay.clear()
  markerEntries = []
  clearTimeout(resolveTimer)
  resolveTimer = null
  infoWindow = null
  if (mapEl.value && markMoved) {
    mapEl.value.removeEventListener('pointerdown', markMoved)
    mapEl.value.removeEventListener('wheel', markMoved)
  }
  markMoved = null
  userMoved = false
  if (map) {
    map.destroy()
    map = null
  }
}

/** 异步把直线升级成真实路网；单段失败就保留直线，不阻塞其它路段 */
async function upgradeRoutes(AMap, groups, gen) {
  for (const group of groups) {
    const lines = overlaysByDay.get(group.dayIndex)?.lines || []
    for (let i = 0; i < group.stops.length - 1; i += 1) {
      const from = group.stops[i]
      const to = group.stops[i + 1]
      const path = await fetchRoutePath(AMap, to.item.travelMode, from, to)
      if (destroyed || gen !== generation) return
      if (path && lines[i]) lines[i].setPath(path)
    }
  }
}

function applyDay() {
  if (!map) return
  infoWindow?.close()
  const showAll = activeDay.value === 0
  const visible = []
  overlaysByDay.forEach((group, dayIndex) => {
    const show = showAll || dayIndex === activeDay.value
    group.overlays.forEach((overlay) => (show ? overlay.show() : overlay.hide()))
    if (show) visible.push(...group.overlays)
  })
  if (visible.length) map.setFitView(visible, true, [60, 40, 60, 40], 15)
  scheduleResolve()
}

async function build() {
  if (!canShow.value) return
  const gen = ++generation
  status.value = 'loading'
  let AMap
  try {
    AMap = await loadAmap()
  } catch (error) {
    if (gen !== generation) return
    console.warn('[itinerary-map] 高德地图加载失败：', error?.message || error)
    status.value = 'error'
    return
  }
  await nextTick()
  if (destroyed || gen !== generation || !mapEl.value) return

  destroyMap()
  AMapApi = AMap
  const first = dayGroups.value[0].stops[0]
  map = new AMap.Map(mapEl.value, {
    zoom: 12,
    center: [first.lng, first.lat],
    viewMode: '2D',
    resizeEnable: true,
    zooms: [4, 18],
  })
  infoWindow = new AMap.InfoWindow({ offset: new AMap.Pixel(0, -18) })
  map.on('click', () => infoWindow?.close())
  // 缩放会改变站点之间的像素距离，需要重新避让；平移不影响相对位置
  map.on('zoomend', scheduleResolve)

  markMoved = () => {
    userMoved = true
  }
  mapEl.value.addEventListener('pointerdown', markMoved)
  mapEl.value.addEventListener('wheel', markMoved, { passive: true })

  dayGroups.value.forEach((group) => {
    const markers = group.stops.map((stop) => {
      const marker = new AMap.Marker({
        position: [stop.lng, stop.lat],
        content: markerContent(stop, group.color),
        offset: new AMap.Pixel(-13, -13),
        // 近距离站点会重叠，让序号小的压在上面，保证路线顺序可读
        zIndex: stop.isLodging ? 120 : 100 - stop.seq,
      })
      marker.on('click', () => {
        infoWindow.setContent(infoContent(stop, group.color))
        infoWindow.open(map, marker.getPosition())
      })
      markerEntries.push({ marker, stop, dayIndex: group.dayIndex })
      return marker
    })

    const lines = []
    for (let i = 0; i < group.stops.length - 1; i += 1) {
      const from = group.stops[i]
      const to = group.stops[i + 1]
      const mode = to.item.travelMode
      const isTransit = mode === 'transit'
      const line = new AMap.Polyline({
        path: [
          [from.lng, from.lat],
          [to.lng, to.lat],
        ],
        strokeColor: group.color,
        strokeWeight: 5,
        strokeOpacity: 0.9,
        isOutline: true,
        outlineColor: '#ffffff',
        borderWeight: 2,
        lineJoin: 'round',
        strokeStyle: isTransit ? 'dashed' : 'solid',
        showDir: !isTransit,
        zIndex: 60,
      })
      lines.push(line)
    }

    const overlays = [...markers, ...lines]
    overlaysByDay.set(group.dayIndex, { overlays, lines })
    map.add(overlays)
  })

  status.value = 'ready'
  applyDay()
  upgradeRoutes(AMap, dayGroups.value, gen).then(() => {
    // 真实路网可能绕出直线包围盒，补完后再适配一次；用户已手动操作则不打断
    if (!destroyed && gen === generation && !userMoved) applyDay()
  })
}

function rebuild() {
  if (!canShow.value) {
    destroyMap()
    return
  }
  build()
}

watch(() => props.days, rebuild)
watch(activeDay, applyDay)

onMounted(build)

onBeforeUnmount(() => {
  destroyed = true
  generation += 1
  destroyMap()
})
</script>

<template>
  <section v-if="canShow" class="card map-card">
    <header class="map-head">
      <div class="map-title-wrap">
        <p class="map-title">路线地图</p>
        <p class="meta">{{ summaryText }}</p>
      </div>
      <div v-if="dayGroups.length > 1" class="day-tabs">
        <button
          type="button"
          class="day-tab"
          :class="{ 'day-tab--active': activeDay === 0 }"
          @click="activeDay = 0"
        >
          全部
        </button>
        <button
          v-for="group in dayGroups"
          :key="group.dayIndex"
          type="button"
          class="day-tab"
          :class="{ 'day-tab--active': activeDay === group.dayIndex }"
          @click="activeDay = group.dayIndex"
        >
          <span class="dot" :style="{ background: group.color }" />
          D{{ group.dayIndex }}
        </button>
      </div>
    </header>

    <div v-show="status !== 'error'" ref="mapEl" class="map-canvas" />
    <div v-if="status === 'error'" class="map-fallback">
      <p class="map-fallback-title">地图暂不可用</p>
      <p class="meta">不影响查看行程，下方的逐日时间线仍然完整</p>
    </div>

    <p class="map-foot meta">{{ footText }}</p>
  </section>
</template>

<style scoped>
.map-card {
  padding: var(--sp-5) var(--sp-6) var(--sp-4);
}

.map-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-4);
  margin-bottom: var(--sp-3);
}

.map-title {
  font-size: var(--fs-h3);
  line-height: var(--lh-h3);
  font-weight: 600;
  letter-spacing: var(--ls-h3);
}

.day-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.day-tab {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 10px;
  border: 1px solid var(--line-strong);
  border-radius: var(--r-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: 11px;
  line-height: 18px;
  transition: color var(--dur-fast) var(--ease), border-color var(--dur-fast) var(--ease);
}

.day-tab:hover {
  color: var(--accent);
  border-color: var(--accent);
}

.day-tab--active {
  color: var(--accent-soft-ink);
  background: var(--accent-soft);
  border-color: transparent;
}

.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex: none;
}

.map-canvas {
  height: 360px;
  border-radius: var(--r-md);
  overflow: hidden;
  background: var(--surface-muted);
}

.map-fallback {
  height: 200px;
  border-radius: var(--r-md);
  background: var(--surface-muted);
  display: grid;
  place-content: center;
  gap: 4px;
  text-align: center;
}

.map-fallback-title {
  font-size: var(--fs-body);
  font-weight: 600;
}

.map-foot {
  margin-top: var(--sp-2);
}

@media (max-width: 620px) {
  .map-card {
    padding: var(--sp-4);
  }

  .map-head {
    align-items: flex-start;
    flex-direction: column;
    gap: var(--sp-2);
  }

  .map-canvas {
    height: 260px;
  }
}
</style>
