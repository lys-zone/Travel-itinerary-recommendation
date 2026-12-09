<script setup>
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'

const props = defineProps({
  poi: { type: Object, required: true },
  /** 由调用方显式声明不可点击（如收藏里 POI 已下架）；默认按可用处理 */
  unavailable: { type: Boolean, default: false },
  /** 批量管理模式：卡片变为可选中的按钮，点击发 select 事件而不是跳详情 */
  selectable: { type: Boolean, default: false },
  selected: { type: Boolean, default: false },
  /** 推荐请求号：跳到详情页后用于把详情浏览归因到对应的 rec_log */
  rid: { type: String, default: '' },
  /** 来源场景：详情页埋点记录用户从哪个列表进入 */
  from: { type: String, default: '' },
})

const emit = defineEmits(['select'])

const isUnavailable = computed(() => props.unavailable)
const tag = computed(() =>
  isUnavailable.value || props.selectable ? 'div' : RouterLink,
)
const linkProps = computed(() => {
  if (isUnavailable.value || props.selectable) return {}
  const query = {}
  if (props.rid) query.rid = props.rid
  if (props.from) query.from = props.from
  return {
    to: {
      path: `/poi/${props.poi.id}`,
      query: Object.keys(query).length ? query : undefined,
    },
  }
})

function onActivate() {
  if (props.selectable) emit('select')
}

function onKeydown(event) {
  if (!props.selectable) return
  if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    emit('select')
  }
}

const imageFailed = ref(false)
watch(
  () => props.poi.coverUrl,
  () => {
    imageFailed.value = false
  },
)

const showImage = computed(() => Boolean(props.poi.coverUrl) && !imageFailed.value)

const badge = computed(() => {
  const distance = props.poi.distance
  if (distance == null) return props.poi.categoryL2 || ''
  return distance >= 1000 ? `${(distance / 1000).toFixed(1)} km` : `${Math.round(distance)} m`
})

const metaLine = computed(() => {
  const poi = props.poi
  const parts = []
  if (poi.rating != null) parts.push(`★ ${Number(poi.rating).toFixed(1)}`)
  const cost = poi.costEstimate ?? poi.avgCost
  // 免费景点和缺省花费都会算出 0，直接不展示，避免「¥0」的误导
  if (cost != null && Number(cost) > 0) parts.push(`¥${Math.round(Number(cost))}`)
  if (poi.stayMinutes) parts.push(`${poi.stayMinutes} 分钟`)
  else if (poi.categoryL2) parts.push(poi.categoryL2)
  return parts.join(' · ')
})
</script>

<template>
  <component
    :is="tag"
    v-bind="linkProps"
    class="poi-card"
    :class="{
      'poi-card--gone': isUnavailable,
      'poi-card--selectable': selectable,
      'poi-card--selected': selectable && selected,
    }"
    :role="selectable ? 'button' : undefined"
    :tabindex="selectable ? 0 : undefined"
    :aria-pressed="selectable ? selected : undefined"
    @click="onActivate"
    @keydown="onKeydown"
  >
    <div class="cover">
      <img
        v-if="showImage"
        :src="poi.coverUrl"
        :alt="poi.name"
        loading="lazy"
        @error="imageFailed = true"
      />
      <!-- 约 20% 的 POI 没有图片，必须有底色占位，避免布局塌陷 -->
      <div v-else class="cover-fallback">
        <span class="micro">{{ poi.categoryL1 || '暂无图片' }}</span>
      </div>
      <span v-if="selectable" class="check micro num" :class="{ 'check--on': selected }" aria-hidden="true">
        {{ selected ? '✓' : '' }}
      </span>
      <span v-else-if="badge" class="badge micro num">{{ badge }}</span>
      <span v-if="isUnavailable" class="badge badge--gone micro">已下架</span>
    </div>

    <div class="body">
      <h3 class="name">{{ poi.name }}</h3>
      <p v-if="metaLine" class="meta num">{{ metaLine }}</p>
      <span v-if="poi.reason" class="reason micro">{{ poi.reason }}</span>
    </div>
  </component>
</template>

<style scoped>
.poi-card {
  display: block;
  background: var(--surface);
  border-radius: var(--r-card);
  box-shadow: var(--shadow-1);
  overflow: hidden;
  transition: transform var(--dur-base) var(--ease),
    box-shadow var(--dur-base) var(--ease);
}

.poi-card:hover {
  transform: translateY(-3px);
  box-shadow: var(--shadow-hover);
}

/* 已下架：不可点击，不再有悬浮抬升 */
.poi-card--gone {
  cursor: default;
}

.poi-card--gone:hover {
  transform: none;
  box-shadow: var(--shadow-1);
}

.poi-card--gone .cover img {
  filter: grayscale(1);
  opacity: 0.7;
}

/* 批量管理：整张卡是选择按钮 */
.poi-card--selectable {
  cursor: pointer;
}

.poi-card--selected {
  box-shadow: 0 0 0 2px var(--accent), var(--shadow-hover);
}

.poi-card--selected:hover {
  box-shadow: 0 0 0 2px var(--accent), var(--shadow-hover);
}

.cover {
  position: relative;
  aspect-ratio: 16 / 10;
  background: var(--surface-muted);
}

.cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.cover-fallback {
  width: 100%;
  height: 100%;
  display: grid;
  place-items: center;
  color: var(--ink-3);
}

.badge {
  position: absolute;
  top: 10px;
  left: 10px;
  padding: 2px 8px;
  border-radius: var(--r-pill);
  background: rgba(255, 255, 255, 0.92);
  backdrop-filter: blur(10px);
  color: var(--ink-1);
}

.badge--gone {
  top: auto;
  bottom: 10px;
  left: 10px;
  right: auto;
  background: rgba(0, 0, 0, 0.62);
  color: var(--ink-inverse);
}

/* 选择圈：放在左上，替代距离角标 */
.check {
  position: absolute;
  top: 10px;
  left: 10px;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.92);
  border: 1px solid rgba(0, 0, 0, 0.18);
  color: var(--ink-inverse);
  display: grid;
  place-items: center;
  font-size: 12px;
  font-weight: 600;
  backdrop-filter: blur(10px);
}

.check--on {
  background: var(--accent);
  border-color: var(--accent);
}

.body {
  padding: 12px 16px 15px;
}

.name {
  font-size: var(--fs-h3);
  line-height: var(--lh-h3);
  letter-spacing: var(--ls-h3);
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.meta {
  margin-top: 4px;
}

.reason {
  display: inline-block;
  max-width: 100%;
  margin-top: var(--sp-2);
  padding: 3px 8px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  vertical-align: middle;
}
</style>
