<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import {
  explainItinerary,
  explainItineraryStream,
  explainPreview,
  explainPreviewStream,
} from '@/api/assistant'

const props = defineProps({
  /** 已保存行程；与 previewId 二选一 */
  itineraryId: { type: Number, default: null },
  /** 未保存的预览快照；优先使用 itineraryId */
  previewId: { type: String, default: '' },
  /** 结果页自动展开并加载讲解；详情页保持手动展开 */
  autoLoad: { type: Boolean, default: false },
})

/** 有已保存行程时按 id 讲解，否则退到预览快照 */
const usePreview = computed(() => !props.itineraryId && Boolean(props.previewId))

const open = ref(false)
const loading = ref(false)
const errorText = ref('')
const data = ref(null)

function reset() {
  data.value = null
  open.value = false
  loading.value = false
  errorText.value = ''
}

function handlers() {
  return {
    overview: (payload) => {
      data.value.overview = payload?.overview || ''
    },
    day: (payload) => {
      if (payload) data.value.days.push(payload)
    },
    tradeoff: (payload) => {
      const text = typeof payload === 'string' ? payload : payload?.text
      if (text) data.value.tradeoffs.push(text)
    },
  }
}

async function load() {
  if (data.value) {
    open.value = !open.value
    return
  }
  if (loading.value) return
  loading.value = true
  errorText.value = ''
  data.value = { overview: '', days: [], tradeoffs: [] }
  open.value = true
  try {
    const streamed = usePreview.value
      ? await explainPreviewStream(props.previewId, handlers())
      : await explainItineraryStream(props.itineraryId, handlers())
    if (!streamed) throw new Error('讲解流为空')
  } catch {
    // 流式不可用时退回一次性接口，展示内容一致
    try {
      const res = usePreview.value
        ? await explainPreview(props.previewId)
        : await explainItinerary(props.itineraryId)
      data.value = res.data
    } catch (error) {
      data.value = null
      errorText.value = error.message || '讲解加载失败，请稍后重试'
    }
  } finally {
    loading.value = false
  }
}

watch(
  [() => props.itineraryId, () => props.previewId],
  () => {
    reset()
    if (props.autoLoad) load()
  },
)

onMounted(() => {
  if (props.autoLoad) load()
})

defineExpose({ reset, load })
</script>

<template>
  <section class="card explanation" aria-label="为什么这样安排">
    <button class="explanation-toggle" type="button" :aria-expanded="open" @click="load">
      <span class="explanation-heading">
        <span class="info-title">为什么这样安排</span>
        <span class="meta">
          {{ open ? '收起讲解' : loading ? '正在生成…' : '查看每天的排程依据' }}
        </span>
      </span>
      <span class="chevron" :class="{ 'chevron--open': open }" aria-hidden="true"></span>
    </button>
    <div v-if="data && open" class="explanation-body">
      <p class="explanation-overview">{{ data.overview }}</p>
      <div class="explanation-grid">
        <article v-for="day in data.days" :key="day.day" class="explanation-day">
          <header class="explanation-day__head">
            <span class="explanation-day__badge">第 {{ day.day }} 天</span>
            <h3 class="explanation-day__title">{{ day.title }}</h3>
          </header>
          <ul>
            <li v-for="reason in day.reasons" :key="reason">{{ reason }}</li>
          </ul>
        </article>
        <div v-if="data.tradeoffs?.length" class="explanation-tradeoffs">
          <h3>权衡与取舍</h3>
          <div class="explanation-tradeoffs__body">
            <p v-for="item in data.tradeoffs" :key="item">{{ item }}</p>
          </div>
        </div>
      </div>
      <p class="explanation-source">讲解由行程实际数据模板生成，不新增景点与费用。</p>
    </div>
    <p v-if="errorText" class="explanation-error" role="alert">{{ errorText }}</p>
  </section>
</template>

<style scoped>
.explanation {
  margin-top: var(--sp-4);
  padding: var(--sp-5) var(--sp-6);
}

.explanation-toggle {
  display: flex;
  align-items: center;
  width: 100%;
  gap: var(--sp-3);
  padding: 0;
  border: 0;
  background: none;
  color: var(--ink-1);
  text-align: left;
  cursor: pointer;
}

.explanation-heading {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.explanation-heading .info-title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.explanation-heading .meta {
  font-size: 12px;
  line-height: 1.5;
}

.explanation-toggle:hover .info-title {
  color: var(--accent);
}

.explanation-toggle .chevron {
  margin-left: auto;
  width: 8px;
  height: 8px;
  border-right: 1.5px solid var(--ink-3);
  border-bottom: 1.5px solid var(--ink-3);
  transform: rotate(45deg);
  transition: transform 0.2s ease;
}

.explanation-toggle .chevron--open {
  transform: rotate(-135deg);
}

.explanation-body {
  margin-top: var(--sp-4);
  padding-top: var(--sp-4);
  border-top: 1px solid var(--line);
}

.explanation-overview {
  max-width: 74ch;
  margin: 0 0 var(--sp-4);
  color: var(--ink-1);
  font-size: 14.5px;
  line-height: 1.85;
}

.explanation-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--sp-3);
}

.explanation-day {
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
  padding: var(--sp-4) var(--sp-5);
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--surface-muted);
}

.explanation-day:last-of-type:nth-child(odd) {
  grid-column: 1 / -1;
}

.explanation-day__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.explanation-day__badge {
  flex: none;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
  font-weight: 600;
  line-height: 1.5;
}

.explanation-day__title {
  margin: 0;
  color: var(--ink-1);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.5;
}

.explanation-day ul {
  display: grid;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.explanation-day li {
  position: relative;
  padding-left: 16px;
  color: var(--ink-2);
  font-size: 14px;
  line-height: 1.75;
}

.explanation-day li::before {
  content: '';
  position: absolute;
  left: 2px;
  top: 9px;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--accent);
  opacity: 0.5;
}

.explanation-tradeoffs {
  grid-column: 1 / -1;
  display: grid;
  grid-template-columns: 112px minmax(0, 1fr);
  gap: var(--sp-3);
  padding: var(--sp-3) var(--sp-4);
  border-left: 3px solid var(--accent);
  border-radius: 0 var(--r-md) var(--r-md) 0;
  background: var(--accent-soft);
}

.explanation-tradeoffs h3 {
  margin: 0;
  color: var(--ink-1);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.75;
}

.explanation-tradeoffs__body p {
  margin: 0;
  color: var(--ink-2);
  font-size: 13.5px;
  line-height: 1.75;
}

.explanation-tradeoffs__body p + p {
  margin-top: 6px;
}

.explanation-source {
  margin: var(--sp-4) 0 0;
  padding-top: var(--sp-3);
  border-top: 1px dashed var(--line);
  color: var(--ink-3);
  font-size: 12px;
  line-height: 1.6;
}

.explanation-error {
  margin-top: var(--sp-3);
  color: var(--danger);
  font-size: 13px;
}

@media (max-width: 720px) {
  .explanation {
    padding: var(--sp-4) var(--sp-5);
  }

  .explanation-grid {
    grid-template-columns: 1fr;
  }

  .explanation-tradeoffs {
    grid-template-columns: 1fr;
    gap: 6px;
  }
}
</style>
