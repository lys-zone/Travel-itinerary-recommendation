<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { copyItinerary, deleteItinerary, fetchItineraries, renameItinerary } from '@/api/itinerary'
import PagerBar from '@/components/PagerBar.vue'

const PAGE_SIZE = 10

const route = useRoute()
const router = useRouter()

const items = ref([])
const total = ref(0)
const page = ref(Math.max(1, Number(route.query.page) || 1))
const loading = ref(false)
const errorText = ref('')
const deletingId = ref(null)
const copyingId = ref(null)
/** 重命名弹窗 */
const renameOpen = ref(false)
const renameTarget = ref(null)
const renameTitle = ref('')
const renameSaving = ref(false)
let requestSeq = 0

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
const subtitle = computed(() => {
  if (loading.value && !items.value.length) return '正在加载…'
  if (!total.value) return '生成后可在这里查看、删除与管理'
  return `共 ${total.value} 份行程`
})

function parseDate(value) {
  if (!value) return null
  const text = String(value)
  const date = new Date(text.length === 10 ? `${text}T00:00:00` : text)
  return Number.isNaN(date.getTime()) ? null : date
}

function formatDate(value) {
  const date = parseDate(value)
  if (!date) return '未记录'
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

function formatDateTime(value) {
  const date = parseDate(value)
  if (!date) return '未记录'
  const pad = (n) => String(n).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

const money = (value) => `¥${Math.round(Number(value) || 0)}`
const distanceText = (meters) => {
  const value = Number(meters) || 0
  if (value <= 0) return '0 m'
  return value >= 1000 ? `${(value / 1000).toFixed(1)} km` : `${Math.round(value)} m`
}

function syncQuery(target) {
  const query = { ...route.query }
  if (target > 1) query.page = String(target)
  else delete query.page
  router.replace({ query })
}

async function load(target = page.value) {
  const seq = ++requestSeq
  loading.value = true
  errorText.value = ''
  try {
    const res = await fetchItineraries({ page: target, size: PAGE_SIZE })
    if (seq !== requestSeq) return
    items.value = res.data.list || []
    total.value = res.data.total || 0
    page.value = target
    // 页码写进 URL，从详情返回时能回到同一页
    syncQuery(target)
    // 手工改 URL 导致页码越界时，回退到最后一页而不是停在空页
    if (!items.value.length && total.value > 0 && target > 1) {
      await load(Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
    }
  } catch (error) {
    if (seq !== requestSeq) return
    items.value = []
    total.value = 0
    errorText.value = error.message || '加载失败，请稍后重试'
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function goPage(next) {
  const target = Math.min(Math.max(1, next), pageCount.value)
  if (target === page.value) return
  load(target)
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

async function remove(item) {
  // 同一时间只允许一个删除请求，避免双击造成重复提交与计数漂移
  if (deletingId.value !== null) return
  try {
    await ElMessageBox.confirm(
      `删除「${item.title}」后无法恢复，确定继续吗？`,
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
  deletingId.value = item.id
  try {
    await deleteItinerary(item.id)
    ElMessage.success('行程已删除')
    total.value = Math.max(0, total.value - 1)
    items.value = items.value.filter((row) => row.id !== item.id)
    if (!items.value.length && page.value > 1) {
      await load(page.value - 1)
    }
  } catch (error) {
    if (error.status === 404) {
      ElMessage.info('该行程已不存在')
      await load(page.value)
    }
  } finally {
    deletingId.value = null
  }
}

function openRename(item) {
  renameTarget.value = item
  renameTitle.value = item.title
  renameOpen.value = true
}

async function submitRename() {
  const title = renameTitle.value.trim()
  if (!title) {
    ElMessage.warning('标题不能为空')
    return
  }
  if (renameSaving.value) return
  renameSaving.value = true
  try {
    await renameItinerary(renameTarget.value.id, title)
    renameTarget.value.title = title
    renameOpen.value = false
    ElMessage.success('已重命名')
  } catch (error) {
    ElMessage.error(error.message || '重命名失败，请稍后重试')
  } finally {
    renameSaving.value = false
  }
}

/** 复制：后端连明细一起复制，副本出现在列表第一页 */
async function duplicate(item) {
  if (copyingId.value !== null) return
  copyingId.value = item.id
  try {
    await copyItinerary(item.id)
    ElMessage.success('已复制为副本')
    await load(1)
    window.scrollTo({ top: 0, behavior: 'smooth' })
  } catch (error) {
    ElMessage.error(error.message || '复制失败，请稍后重试')
  } finally {
    copyingId.value = null
  }
}

onMounted(() => load(page.value))
</script>

<template>
  <section class="page trips-page">
    <header class="page-head trips-head">
      <div>
        <h1 class="display">我的行程</h1>
        <p class="meta sub">{{ subtitle }}</p>
      </div>
      <router-link to="/itinerary/plan" class="btn btn--primary">规划新行程</router-link>
    </header>

    <div v-if="loading && !items.length" class="trips">
      <div v-for="n in 3" :key="n" class="skeleton-trip card" />
    </div>

    <div v-else-if="errorText" class="empty card">
      <p class="h3">加载失败</p>
      <p class="meta empty-hint">{{ errorText }}</p>
      <button class="btn btn--ghost" type="button" @click="load(page)">重试</button>
    </div>

    <div v-else-if="items.length" class="trips" :class="{ dim: loading }">
      <article v-for="item in items" :key="item.id" class="trip card">
        <router-link class="trip-main" :to="`/itinerary/${item.id}`">
          <span class="status" :class="{ 'status--warn': item.status === 'draft' }">
            {{ item.status === 'draft' ? '草稿' : '已生成' }}
          </span>
          <p class="trip-title">{{ item.title }}</p>
          <p class="meta">
            {{ formatDate(item.startDate) }} 起 · {{ item.days }} 天 {{ item.nights }} 晚
          </p>
        </router-link>

        <div class="trip-side">
          <div class="trip-stats num">
            <span class="cost">{{ money(item.totalCost) }}</span>
            <span>交通 {{ item.totalTravelMinutes || 0 }} 分</span>
            <span>{{ distanceText(item.totalDistanceM) }}</span>
          </div>
          <p class="meta trip-created num">生成于 {{ formatDateTime(item.createdAt) }}</p>
          <div class="trip-actions">
            <router-link class="text-link" :to="`/itinerary/${item.id}`">查看详情</router-link>
            <button class="text-link" type="button" @click="openRename(item)">重命名</button>
            <button
              class="text-link"
              type="button"
              :disabled="copyingId !== null"
              @click="duplicate(item)"
            >
              {{ copyingId === item.id ? '复制中…' : '复制' }}
            </button>
            <button
              class="text-danger"
              type="button"
              :disabled="deletingId !== null"
              @click="remove(item)"
            >
              {{ deletingId === item.id ? '删除中…' : '删除' }}
            </button>
          </div>
        </div>
      </article>
    </div>

    <div v-else class="empty card">
      <p class="h3">还没有生成过行程</p>
      <p class="meta empty-hint">设置天数与偏好，几秒钟就能得到一份逐日路线</p>
      <router-link to="/itinerary/plan" class="btn btn--primary">去规划</router-link>
    </div>

    <PagerBar
      v-if="items.length"
      :page="page"
      :page-count="pageCount"
      :total="total"
      :disabled="loading"
      @change="goPage"
    />

    <el-dialog v-model="renameOpen" title="重命名行程" width="420px" align-center>
      <el-input
        v-model="renameTitle"
        maxlength="64"
        show-word-limit
        placeholder="输入行程标题"
        @keyup.enter="submitRename"
      />
      <template #footer>
        <button class="btn btn--ghost" type="button" @click="renameOpen = false">取消</button>
        <button class="btn btn--primary" type="button" :disabled="renameSaving" @click="submitRename">
          {{ renameSaving ? '保存中…' : '保存' }}
        </button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.trips-page {
  padding-top: var(--sp-6);
}

.trips-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-4);
}

.sub {
  margin-top: var(--sp-2);
}

.trips {
  display: grid;
  gap: var(--sp-3);
  margin-top: var(--sp-5);
  transition: opacity var(--dur-fast) var(--ease);
}

.trips.dim {
  opacity: 0.45;
  pointer-events: none;
}

.trip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-5);
  padding: var(--sp-5) var(--sp-6);
  transition: box-shadow var(--dur-base) var(--ease);
}

.trip:hover {
  box-shadow: var(--shadow-hover);
}

.trip-main {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.status {
  justify-self: start;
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

.trip-title {
  font-size: 16px;
  line-height: 1.4;
  font-weight: 600;
  letter-spacing: -0.01em;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  transition: color var(--dur-fast) var(--ease);
}

.trip-main:hover .trip-title {
  color: var(--accent);
}

.trip-side {
  display: grid;
  gap: 6px;
  justify-items: end;
  flex: none;
}

.trip-stats {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: var(--sp-3);
  font-size: 12.5px;
  color: var(--ink-2);
}

.trip-stats .cost {
  color: var(--ink-1);
  font-weight: 600;
}

.trip-created {
  font-size: 11px;
}

.trip-actions {
  display: flex;
  align-items: center;
  gap: var(--sp-4);
  margin-top: 2px;
}

.text-link {
  font-size: 12.5px;
  color: var(--accent);
}

.text-link:hover {
  color: var(--accent-hover);
}

.text-link:disabled {
  opacity: 0.5;
  cursor: default;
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

/* 骨架 / 空态 */
.skeleton-trip {
  height: 96px;
  animation: pulse 1.4s ease-in-out infinite;
}

.empty {
  margin-top: var(--sp-5);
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
  .trips-head {
    align-items: flex-start;
  }

  .trip {
    flex-direction: column;
    align-items: stretch;
    gap: var(--sp-3);
  }

  .trip-side {
    justify-items: start;
  }

  .trip-stats {
    justify-content: flex-start;
  }

  .trip-actions {
    justify-content: flex-start;
  }
}
</style>
