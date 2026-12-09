<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { fetchSharedItinerary, fetchSharedItineraryPdf } from '@/api/itinerary'
import ItineraryMap from '@/components/ItineraryMap.vue'
import ItineraryTimeline from '@/components/ItineraryTimeline.vue'
import { downloadBlob } from '@/utils/download'

const route = useRoute()

const detail = ref(null)
const loading = ref(true)
const errorText = ref('')
const pdfLoading = ref(false)

const token = computed(() =>
  typeof route.params.token === 'string' ? route.params.token : '',
)
const isDraft = computed(() => detail.value?.status === 'draft')

const meta = computed(() => {
  const d = detail.value
  if (!d) return ''
  const parts = []
  if (d.startDate) parts.push(`${d.startDate} 起`)
  parts.push(`${d.dayCount} 天 ${d.nights} 晚`)
  return parts.join(' · ')
})

const money = (value) => `¥${Math.round(Number(value) || 0)}`
const distanceText = (meters) => {
  const value = Number(meters) || 0
  if (value <= 0) return '0 m'
  return value >= 1000 ? `${(value / 1000).toFixed(1)} km` : `${Math.round(value)} m`
}

async function load() {
  if (!token.value) {
    loading.value = false
    errorText.value = '分享链接无效或已取消'
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    const res = await fetchSharedItinerary(token.value)
    detail.value = res.data
  } catch (error) {
    detail.value = null
    errorText.value =
      error.status === 404 ? '分享链接无效或已取消' : error.message || '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

async function downloadPdf() {
  if (!detail.value || pdfLoading.value) return
  pdfLoading.value = true
  try {
    const blob = await fetchSharedItineraryPdf(token.value)
    downloadBlob(blob, `${detail.value.title || '行程'}.pdf`)
  } catch (error) {
    ElMessage.error(error.message || 'PDF 生成失败，请稍后重试')
  } finally {
    pdfLoading.value = false
  }
}

watch(() => route.params.token, load)
onMounted(load)
</script>

<template>
  <section class="page share-page">
    <header class="share-top">
      <router-link to="/" class="share-brand">
        <span class="share-mark">旅</span>
        <span class="share-name">旅荐</span>
      </router-link>
      <span class="share-badge">公开分享 · 只读</span>
      <router-link to="/itinerary/plan" class="btn btn--primary share-plan">
        规划我的行程
      </router-link>
    </header>

    <div class="share-shell">
      <div v-if="loading">
        <div class="card skeleton-head" />
        <div class="card skeleton-day" />
        <div class="card skeleton-day" />
      </div>

      <div v-else-if="errorText" class="card empty">
        <p class="eyebrow">分享的行程</p>
        <p class="h3 empty-title">{{ errorText }}</p>
        <p class="meta empty-hint">链接可能已过期，或分享已被取消，请联系分享者重新生成</p>
        <router-link to="/" class="btn btn--ghost">去发现</router-link>
      </div>

      <template v-else-if="detail">
        <div class="card head">
          <div class="head-top">
            <span class="eyebrow">分享的行程</span>
            <span class="status" :class="{ 'status--warn': isDraft }">
              {{ isDraft ? '草稿' : '只读' }}
            </span>
          </div>
          <h1 class="title head-title">{{ detail.title }}</h1>
          <p class="meta">{{ meta }}</p>

          <div class="stats">
            <div class="stat">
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
          这份行程有硬约束未完全满足，仅供参考。
        </p>

        <p class="readonly-note meta">
          此页为只读分享，仅展示路线与花费，不包含个人画像与生成参数。
        </p>

        <div class="share-download">
          <button
            class="btn btn--ghost"
            type="button"
            :disabled="pdfLoading"
            @click="downloadPdf"
          >
            {{ pdfLoading ? '生成中…' : '下载 PDF' }}
          </button>
          <span class="meta">保存到本地后可直接发给朋友</span>
        </div>

        <ItineraryMap :days="detail.days" />

        <ItineraryTimeline :days="detail.days" />

        <div class="card cta">
          <div class="cta-text">
            <p class="h3">想按自己的偏好来一份？</p>
            <p class="meta">设置天数与兴趣，几秒钟生成逐日路线。</p>
          </div>
          <div class="cta-actions">
            <router-link to="/itinerary/plan" class="btn btn--primary">规划我的行程</router-link>
            <router-link to="/search" class="btn btn--ghost">逛逛杭州</router-link>
          </div>
        </div>
      </template>
    </div>
  </section>
</template>

<style scoped>
.share-page {
  padding-top: var(--sp-5);
}

/* 独立布局的顶栏：只保留品牌与一个转化入口 */
.share-top {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  max-width: 880px;
  margin: 0 auto var(--sp-5);
  padding: 0 var(--sp-1);
}

.share-brand {
  display: inline-flex;
  align-items: center;
  gap: var(--sp-2);
}

.share-mark {
  width: 22px;
  height: 22px;
  border-radius: 7px;
  background: var(--fill-dark);
  color: var(--ink-inverse);
  font-size: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.share-name {
  font-size: 13.5px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.share-badge {
  padding: 2px 8px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  color: var(--ink-3);
  font-size: 11px;
  line-height: 16px;
}

.share-plan {
  margin-left: auto;
  height: 32px;
  padding: 0 var(--sp-4);
  font-size: 13px;
}

.share-shell {
  max-width: 880px;
  margin: 0 auto;
}

.eyebrow {
  font-size: 11px;
  letter-spacing: 0.06em;
  color: var(--ink-3);
}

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

.head-title {
  margin-top: var(--sp-2);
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
}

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

.readonly-note {
  margin: var(--sp-4) 0 0;
}

.share-download {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  margin: var(--sp-3) 0 var(--sp-4);
}

.cta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-5);
  margin-top: var(--sp-4);
  padding: var(--sp-5) var(--sp-6);
}

.cta-text .meta {
  margin-top: 4px;
}

.cta-actions {
  display: flex;
  gap: var(--sp-3);
  flex: none;
}

/* 空态与骨架 */
.empty {
  padding: 64px 24px;
  text-align: center;
}

.empty-title {
  margin-top: var(--sp-2);
}

.empty-hint {
  margin: var(--sp-2) 0 var(--sp-5);
}

.skeleton-head {
  height: 190px;
  animation: pulse 1.4s ease-in-out infinite;
}

.skeleton-day {
  height: 180px;
  margin-top: var(--sp-4);
  animation: pulse 1.4s ease-in-out infinite;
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

  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--sp-4);
  }

  .cta {
    flex-direction: column;
    align-items: stretch;
    padding: var(--sp-5);
  }

  .cta-actions {
    justify-content: space-between;
  }
}
</style>
