<script setup>
import { computed, ref } from 'vue'

const props = defineProps({
  card: { type: Object, required: true },
})
const emit = defineEmits(['open'])

const expanded = ref(false)
const allDays = computed(() => props.card?.dayList || [])
const visibleDays = computed(() => (expanded.value ? allDays.value : allDays.value.slice(0, 3)))
const hiddenDays = computed(() => Math.max(0, allDays.value.length - 3))

const metaLine = computed(() => {
  const card = props.card || {}
  const parts = []
  if (card.days) parts.push(`${card.days} 天${card.nights != null ? ` ${card.nights} 晚` : ''}`)
  if (card.totalPois) parts.push(`${card.totalPois} 个点`)
  if (Number(card.totalCost) > 0) parts.push(`预估 ¥${Math.round(card.totalCost)}`)
  if (Number(card.totalTravelMinutes) > 0) {
    parts.push(`移动 ${Math.round((card.totalTravelMinutes / 60) * 10) / 10} 小时`)
  }
  return parts.join(' · ')
})

function label(item) {
  if (item.itemType === 'lodging') return `住宿 · ${item.name || '酒店'}`
  if (item.itemType === 'meal') return item.name || '用餐'
  return item.name || '行程点'
}
</script>

<template>
  <article class="itinerary-card">
    <header class="itinerary-card__head">
      <strong>{{ card.title || '杭州行程' }}</strong>
      <span class="meta">{{ metaLine }}</span>
    </header>

    <p v-if="card.understood" class="meta">{{ card.understood }}</p>

    <div v-if="card.assumptions?.length || card.warnings?.length" class="itinerary-card__chips">
      <span v-for="item in card.assumptions" :key="`a-${item}`" class="chip">{{ item }}</span>
      <span v-for="item in card.warnings" :key="`w-${item}`" class="chip chip--warn">{{ item }}</span>
    </div>

    <div class="itinerary-card__days">
      <section v-for="day in visibleDays" :key="day.dayIndex" class="itinerary-day">
        <p class="itinerary-day__title">
          D{{ day.dayIndex }} <span class="meta">{{ day.date }}</span>
        </p>
        <ul class="itinerary-day__items">
          <li v-for="(item, index) in day.items" :key="`${day.dayIndex}-${index}`">
            <span class="meta itinerary-time">{{ item.arriveTime || '—' }}</span>
            <span class="itinerary-name">{{ label(item) }}</span>
            <span class="meta">{{ item.stayMinutes ? `${item.stayMinutes} 分钟` : '' }}</span>
          </li>
        </ul>
      </section>
    </div>

    <p v-if="hiddenDays && !expanded" class="meta">还有 {{ hiddenDays }} 天，展开可看全部。</p>
    <p v-if="card.feasible === false" class="itinerary-warn">
      {{ card.reason || '部分约束未能完全满足，可以继续让我调整。' }}
    </p>

    <footer class="itinerary-card__actions">
      <button v-if="hiddenDays" class="mini" type="button" @click="expanded = !expanded">
        {{ expanded ? '收起' : '展开全部' }}
      </button>
      <button class="mini mini--primary" type="button" @click="emit('open', card.itineraryId)">查看行程</button>
    </footer>
  </article>
</template>

<style scoped>
.itinerary-card {
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--surface);
  padding: var(--sp-3);
  box-shadow: var(--shadow-1);
}
.itinerary-card__head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--sp-2);
  margin-bottom: var(--sp-2);
}
.itinerary-card__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: var(--sp-2) 0;
}
.chip {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--accent-soft);
  font-size: 12px;
  color: var(--ink);
}
.chip--warn {
  background: rgba(200, 120, 0, 0.12);
}
.itinerary-card__days {
  display: grid;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
}
.itinerary-day {
  padding-top: var(--sp-2);
  border-top: 1px dashed var(--line);
}
.itinerary-day:first-child {
  padding-top: 0;
  border-top: none;
}
.itinerary-day__title {
  margin: 0 0 6px;
  font-weight: 600;
  font-size: 13px;
}
.itinerary-day__items {
  margin: 0;
  padding: 0;
  list-style: none;
  display: grid;
  gap: 4px;
}
.itinerary-day__items li {
  display: grid;
  grid-template-columns: 42px 1fr auto;
  gap: var(--sp-2);
  align-items: baseline;
}
.itinerary-time {
  font-size: 12px;
}
.itinerary-name {
  font-size: 13px;
}
.itinerary-warn {
  margin-top: var(--sp-2);
  color: var(--warn);
  font-size: 12px;
}
.itinerary-card__actions {
  display: flex;
  justify-content: flex-end;
  gap: var(--sp-2);
  margin-top: var(--sp-3);
}
.mini {
  padding: 6px 12px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--bg);
  color: var(--ink);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}
.mini--primary {
  border-color: var(--accent);
  background: var(--accent);
  color: #fff;
}
</style>
