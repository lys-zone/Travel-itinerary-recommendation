<script setup>
import { onMounted, reactive, watch } from 'vue'
import { fetchItineraryWeather, fetchPreviewWeather } from '@/api/itinerary'

const props = defineProps({
  /** 已保存行程；与 previewId 二选一 */
  itineraryId: { type: Number, default: null },
  /** 未保存的预览快照；优先使用 itineraryId */
  previewId: { type: String, default: '' },
  /** 天数变化（加/减天）时重新拉取预报 */
  dayCount: { type: Number, default: 0 },
})

/** 天气失败不影响行程主内容，只是不显示天气卡片 */
const weather = reactive({ available: false, days: [] })

async function load() {
  weather.available = false
  weather.days = []
  if (!props.itineraryId && !props.previewId) return
  try {
    const res = props.itineraryId
      ? await fetchItineraryWeather(props.itineraryId)
      : await fetchPreviewWeather(props.previewId)
    weather.available = Boolean(res.data?.available)
    weather.days = res.data?.days || []
  } catch {
    weather.available = false
    weather.days = []
  }
}

watch([() => props.itineraryId, () => props.previewId, () => props.dayCount], load)
onMounted(load)
</script>

<template>
  <section
    v-if="weather.available && weather.days.length"
    class="card weather"
    aria-label="出行天气与穿衣"
  >
    <div class="weather-head">
      <p class="info-title">出行天气与穿衣</p>
      <span class="meta">高德天气 · 仅覆盖未来 4 天</span>
    </div>
    <ul class="weather-list">
      <li v-for="day in weather.days" :key="day.date" class="weather-row">
        <span class="weather-date num">{{ day.date }} · {{ day.week }}</span>
        <span class="weather-desc">
          {{ day.dayWeather || '—' }} {{ day.dayTemp ?? '—' }}° / {{ day.nightTemp ?? '—' }}°
        </span>
        <span class="weather-tip">{{ day.tip }}</span>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.weather {
  margin-top: var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
}

.weather-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--sp-3);
  flex-wrap: wrap;
}

.info-title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.weather-list {
  display: grid;
  gap: var(--sp-2);
  margin-top: var(--sp-3);
  padding: 0;
  list-style: none;
}

.weather-row {
  display: flex;
  align-items: baseline;
  gap: var(--sp-3);
  flex-wrap: wrap;
  padding: 8px 12px;
  border-radius: var(--r-sm);
  background: var(--surface-muted);
}

.weather-date {
  font-size: 12.5px;
  color: var(--ink-2);
  flex: none;
}

.weather-desc {
  font-size: 13px;
  color: var(--ink-1);
}

.weather-tip {
  font-size: 12.5px;
  color: var(--ink-2);
  margin-left: auto;
}
</style>
