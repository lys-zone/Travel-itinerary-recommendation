<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deletePost, fetchPost, likePost, unlikePost } from '@/api/community'
import CommentSection from '@/components/CommentSection.vue'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const post = ref(null)
const loading = ref(true)
const errorText = ref('')
const liking = ref(false)

const postId = computed(() => route.params.id)
const isOwner = computed(() =>
  Boolean(auth.isLoggedIn && post.value && auth.user?.id === post.value.userId),
)

function formatDate(value) {
  if (!value) return ''
  return value.replace('T', ' ').slice(0, 16)
}

async function load() {
  loading.value = true
  errorText.value = ''
  try {
    const res = await fetchPost(postId.value)
    post.value = res.data
  } catch (error) {
    post.value = null
    errorText.value = error.status === 404 ? '这篇游记不存在或已删除' : error.message || '加载失败'
  } finally {
    loading.value = false
  }
}

function requireLogin() {
  if (auth.isLoggedIn) return true
  router.push({ path: '/login', query: { redirect: route.fullPath } })
  return false
}

async function toggleLike() {
  if (!requireLogin() || liking.value) return
  liking.value = true
  try {
    const res = post.value.liked ? await unlikePost(postId.value) : await likePost(postId.value)
    post.value.liked = res.data.liked
    post.value.likeCount = res.data.likeCount
  } catch {
    // http 层已提示
  } finally {
    liking.value = false
  }
}

async function remove() {
  try {
    await ElMessageBox.confirm('删除后不可恢复，确定删除这篇游记？', '删除游记', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await deletePost(postId.value)
    ElMessage.success('已删除')
    router.replace({ name: 'community' })
  } catch {
    // http 层已提示
  }
}

onMounted(load)
</script>

<template>
  <section class="page detail">
    <router-link to="/community" class="back meta">← 返回社区</router-link>

    <p v-if="loading" class="meta loading">加载中…</p>

    <div v-else-if="!post" class="empty card">
      <p class="h3">{{ errorText || '加载失败' }}</p>
      <button class="btn btn--ghost" type="button" @click="load">重试</button>
    </div>

    <article v-else>
      <header class="head">
        <h1 class="title">
          {{ post.title }}
          <span v-if="post.verifiedPurchase" class="verified">已购</span>
        </h1>
        <div class="byline">
          <div class="avatar">{{ (post.authorNickname || '旅')[0] }}</div>
          <div>
            <div class="name">{{ post.authorNickname || '旅行者' }}</div>
            <div class="meta num">
              {{ formatDate(post.createdAt) }} · {{ post.viewCount || 0 }} 次浏览
            </div>
          </div>
          <div v-if="isOwner" class="owner-ops">
            <router-link :to="{ name: 'post-edit', params: { id: post.id } }" class="btn btn--ghost">
              编辑
            </router-link>
            <button class="btn btn--danger" type="button" @click="remove">删除</button>
          </div>
        </div>
      </header>

      <div v-if="post.imageUrls?.length" class="gallery">
        <el-image
          v-for="(url, index) in post.imageUrls"
          :key="url"
          :src="url"
          :preview-src-list="post.imageUrls"
          :initial-index="index"
          fit="cover"
          class="shot"
          preview-teleported
        />
      </div>

      <p class="content">{{ post.content }}</p>

      <div v-if="post.pois?.length" class="pois">
        <span class="meta label">相关地点</span>
        <router-link
          v-for="poi in post.pois"
          :key="poi.id"
          :to="{ name: 'poi-detail', params: { id: poi.id } }"
          class="poi-chip"
        >
          {{ poi.name }}
        </router-link>
      </div>

      <div class="actions">
        <button
          class="btn"
          :class="post.liked ? 'btn--primary' : 'btn--ghost'"
          type="button"
          :disabled="liking"
          @click="toggleLike"
        >
          {{ post.liked ? '已点赞' : '点赞' }} · {{ post.likeCount || 0 }}
        </button>
        <span class="meta num">{{ post.commentCount || 0 }} 条评论</span>
      </div>

      <CommentSection target="post" :target-id="post.id" />
    </article>
  </section>
</template>

<style scoped>
.detail {
  padding-top: var(--sp-6);
  max-width: 860px;
}

.back {
  display: inline-block;
  margin-bottom: var(--sp-4);
}

.loading {
  padding: var(--sp-7) 0;
}

.empty {
  padding: 64px 24px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--sp-4);
}

.verified {
  display: inline-block;
  margin-left: 10px;
  font-size: 11px;
  font-weight: 600;
  line-height: 18px;
  padding: 0 8px;
  border-radius: var(--r-pill);
  background: var(--accent);
  color: #fff;
  vertical-align: 2px;
}

.head {
  margin-bottom: var(--sp-5);
}

.byline {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  margin-top: var(--sp-4);
}

.avatar {
  width: 38px;
  height: 38px;
  border-radius: 50%;
  background: var(--fill-dark);
  color: var(--ink-inverse);
  display: flex;
  align-items: center;
  justify-content: center;
}

.name {
  font-size: 13px;
  font-weight: 600;
}

.owner-ops {
  margin-left: auto;
  display: flex;
  gap: var(--sp-2);
}

.owner-ops .btn {
  height: 32px;
  padding: 0 var(--sp-4);
  font-size: 12.5px;
}

.gallery {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--sp-2);
  margin-bottom: var(--sp-5);
}

.shot {
  height: 190px;
  border-radius: var(--r-md);
  overflow: hidden;
}

.content {
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 14px;
  line-height: 26px;
  color: var(--ink-1);
}

.pois {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-5);
}

.poi-chip {
  font-size: 12px;
  line-height: 26px;
  padding: 0 12px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
}

.actions {
  display: flex;
  align-items: center;
  gap: var(--sp-4);
  margin-top: var(--sp-6);
  padding-top: var(--sp-4);
  border-top: 1px solid var(--line);
}

@media (max-width: 620px) {
  .gallery {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .shot {
    height: 140px;
  }
}
</style>
