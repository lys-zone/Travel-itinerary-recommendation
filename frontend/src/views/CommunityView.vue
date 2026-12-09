<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchPosts } from '@/api/community'
import PostCard from '@/components/PostCard.vue'
import PagerBar from '@/components/PagerBar.vue'
import { useAuthStore } from '@/stores/auth'

const PAGE_SIZE = 9

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const keyword = ref(typeof route.query.q === 'string' ? route.query.q : '')
const sort = ref(route.query.sort === 'hot' ? 'hot' : 'latest')
const page = ref(Math.max(1, Number(route.query.page) || 1))

const items = ref([])
const total = ref(0)
const loading = ref(false)
const errorText = ref('')

let requestSeq = 0

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
const emptyHint = computed(() => {
  if (errorText.value) return errorText.value
  if (keyword.value.trim()) return `没有与「${keyword.value.trim()}」相关的游记，换个词试试`
  return '还没有人分享游记，来做第一个作者吧'
})

function syncQuery() {
  const query = {}
  if (keyword.value.trim()) query.q = keyword.value.trim()
  if (sort.value === 'hot') query.sort = 'hot'
  if (page.value > 1) query.page = String(page.value)
  router.replace({ name: 'community', query })
}

async function load() {
  const seq = ++requestSeq
  loading.value = true
  errorText.value = ''
  try {
    const res = await fetchPosts({
      page: page.value,
      size: PAGE_SIZE,
      sort: sort.value,
      keyword: keyword.value.trim() || undefined,
    })
    if (seq !== requestSeq) return
    items.value = res.data.list || []
    total.value = res.data.total || 0
  } catch (error) {
    if (seq !== requestSeq) return
    items.value = []
    total.value = 0
    errorText.value = error.message || '加载失败，请稍后重试'
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function search() {
  page.value = 1
  syncQuery()
  load()
}

function switchSort(next) {
  if (sort.value === next) return
  sort.value = next
  page.value = 1
  syncQuery()
  load()
}

function goPage(next) {
  page.value = next
  syncQuery()
  load()
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

function goCreate() {
  router.push({ name: 'post-editor' })
}

onMounted(load)
</script>

<template>
  <section class="page community">
    <header class="head">
      <div>
        <h1 class="display">旅行社区</h1>
        <p class="meta sub">看看别人怎么玩，也把你的路线写下来</p>
      </div>
      <button class="btn btn--primary" type="button" @click="goCreate">
        {{ auth.isLoggedIn ? '发布游记' : '登录后发布' }}
      </button>
    </header>

    <div class="toolbar">
      <div class="tabs">
        <button class="pill" :class="{ 'pill--active': sort === 'latest' }" type="button" @click="switchSort('latest')">
          最新
        </button>
        <button class="pill" :class="{ 'pill--active': sort === 'hot' }" type="button" @click="switchSort('hot')">
          热门
        </button>
      </div>
      <form class="search-bar" @submit.prevent="search">
        <el-input
          v-model="keyword"
          clearable
          placeholder="搜索游记标题或正文…"
          @keyup.enter="search"
          @clear="search"
        />
        <button class="btn btn--ghost" type="submit">搜索</button>
      </form>
    </div>

    <p v-if="!loading && !errorText && total" class="meta num result-line">共 {{ total }} 篇游记</p>

    <div v-if="loading && !items.length" class="grid">
      <div v-for="n in 6" :key="n" class="skeleton card" />
    </div>

    <div v-else-if="items.length" class="grid" :class="{ dim: loading }">
      <PostCard v-for="post in items" :key="post.id" :post="post" />
    </div>

    <div v-else class="empty card">
      <p class="h3">{{ errorText ? '加载失败' : '还没有游记' }}</p>
      <p class="meta empty-hint">{{ emptyHint }}</p>
      <button class="btn btn--ghost" type="button" @click="load">重试</button>
    </div>

    <PagerBar :page="page" :page-count="pageCount" :total="total" @change="goPage" />
  </section>
</template>

<style scoped>
.community {
  padding-top: var(--sp-6);
}

.head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-4);
  flex-wrap: wrap;
}

.sub {
  margin-top: var(--sp-2);
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-4);
  flex-wrap: wrap;
  margin: var(--sp-5) 0 var(--sp-3);
}

.tabs {
  display: flex;
  gap: var(--sp-2);
}

.search-bar {
  display: flex;
  gap: var(--sp-2);
  width: min(420px, 100%);
}

.result-line {
  margin-bottom: var(--sp-3);
}

.grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--sp-4);
  transition: opacity var(--dur-fast) var(--ease);
}

.grid.dim {
  opacity: 0.45;
  pointer-events: none;
}

.skeleton {
  height: 268px;
  background: linear-gradient(90deg, var(--surface) 25%, var(--surface-muted) 37%, var(--surface) 63%);
  background-size: 400% 100%;
  animation: shimmer 1.3s infinite;
}

@keyframes shimmer {
  0% {
    background-position: 100% 50%;
  }
  100% {
    background-position: 0 50%;
  }
}

.empty {
  padding: 64px 24px;
  text-align: center;
}

.empty-hint {
  margin: var(--sp-2) 0 var(--sp-5);
}

@media (max-width: 900px) {
  .grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 620px) {
  .grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
