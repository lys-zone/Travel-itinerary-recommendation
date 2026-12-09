<script setup>
import { computed } from 'vue'
import { useRouter } from 'vue-router'

const props = defineProps({
  post: { type: Object, required: true },
})

const router = useRouter()

const coverStyle = computed(() =>
  props.post.coverUrl ? { backgroundImage: `url(${props.post.coverUrl})` } : {},
)

function formatDate(value) {
  if (!value) return ''
  return value.replace('T', ' ').slice(0, 16)
}

function open() {
  router.push({ name: 'post-detail', params: { id: props.post.id } })
}
</script>

<template>
  <article class="post-card card" @click="open">
    <div class="cover" :style="coverStyle">
      <span v-if="!post.coverUrl" class="cover-fallback">旅荐社区</span>
    </div>
    <div class="body">
      <h3 class="post-title">{{ post.title }}</h3>
      <div v-if="post.verifiedPurchase || post.poiNames?.length" class="tags">
        <span v-if="post.verifiedPurchase" class="tag tag--verified">已购</span>
        <span v-for="name in post.poiNames?.slice(0, 3)" :key="name" class="tag">{{ name }}</span>
      </div>
      <footer class="foot">
        <span class="author">
          {{ post.authorNickname || '旅行者' }}
          <span class="meta dot">·</span>
          <span class="meta num">{{ formatDate(post.createdAt) }}</span>
        </span>
        <span class="stats meta num">
          <span>{{ post.likeCount || 0 }} 赞</span>
          <span>{{ post.commentCount || 0 }} 评</span>
        </span>
      </footer>
    </div>
  </article>
</template>

<style scoped>
.post-card {
  overflow: hidden;
  cursor: pointer;
  transition: box-shadow var(--dur-base) var(--ease), transform var(--dur-base) var(--ease);
}

.post-card:hover {
  box-shadow: var(--shadow-hover);
  transform: translateY(-2px);
}

.cover {
  height: 172px;
  background-color: var(--surface-muted);
  background-size: cover;
  background-position: center;
  display: flex;
  align-items: center;
  justify-content: center;
}

.cover-fallback {
  font-size: 12px;
  letter-spacing: 0.12em;
  color: var(--ink-3);
}

.body {
  padding: var(--sp-4) var(--sp-4) var(--sp-3);
}

.post-title {
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
  letter-spacing: -0.01em;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-1);
  margin-top: var(--sp-2);
}

.tag {
  font-size: 11px;
  line-height: 18px;
  padding: 0 8px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
}

.tag--verified {
  background: var(--accent);
  color: #fff;
  font-weight: 600;
}

.foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
  margin-top: var(--sp-3);
}

.author {
  font-size: 12px;
  color: var(--ink-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dot {
  margin: 0 4px;
}

.stats {
  display: inline-flex;
  gap: var(--sp-2);
  flex-shrink: 0;
}
</style>
