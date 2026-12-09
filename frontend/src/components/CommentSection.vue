<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createComment, deleteComment, fetchComments } from '@/api/community'
import { useAuthStore } from '@/stores/auth'
import PagerBar from '@/components/PagerBar.vue'

const props = defineProps({
  target: { type: String, default: 'post' },
  targetId: { type: [Number, String], required: true },
})

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const PAGE_SIZE = 10
const page = ref(1)
const total = ref(0)
const items = ref([])
const loading = ref(false)
const text = ref('')
const submitting = ref(false)
const parentId = ref(null)
const replyToUserId = ref(null)
const replyToNickname = ref('')

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
const placeholder = computed(() =>
  replyToNickname.value ? `回复 @${replyToNickname.value}…` : '说点什么…',
)

function formatDate(value) {
  if (!value) return ''
  return value.replace('T', ' ').slice(0, 16)
}

async function load() {
  loading.value = true
  try {
    const res = await fetchComments(props.target, props.targetId, {
      page: page.value,
      size: PAGE_SIZE,
    })
    items.value = res.data.list || []
    total.value = res.data.total || 0
  } catch {
    items.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function requireLogin() {
  if (auth.isLoggedIn) return true
  router.push({ path: '/login', query: { redirect: route.fullPath } })
  return false
}

function startReply(comment) {
  if (!requireLogin()) return
  parentId.value = comment.id
  replyToUserId.value = comment.userId
  replyToNickname.value = comment.nickname || ''
}

function cancelReply() {
  parentId.value = null
  replyToUserId.value = null
  replyToNickname.value = ''
}

async function submit() {
  if (!requireLogin()) return
  const content = text.value.trim()
  if (!content) {
    ElMessage.warning('评论内容不能为空')
    return
  }
  submitting.value = true
  try {
    await createComment(props.target, props.targetId, {
      content,
      parentId: parentId.value || undefined,
      replyToUserId: replyToUserId.value || undefined,
    })
    text.value = ''
    const wasReply = Boolean(parentId.value)
    cancelReply()
    if (!wasReply) page.value = 1
    await load()
    ElMessage.success('评论成功')
  } catch {
    // http 层已提示
  } finally {
    submitting.value = false
  }
}

async function remove(comment) {
  try {
    await ElMessageBox.confirm('删除后不可恢复，确定删除这条评论？', '删除评论', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await deleteComment(comment.id)
    ElMessage.success('已删除')
    await load()
  } catch {
    // http 层已提示
  }
}

function canDelete(comment) {
  return auth.isLoggedIn && auth.user?.id === comment.userId
}

function goPage(next) {
  page.value = next
  load()
}

watch(() => [props.target, props.targetId], () => {
  page.value = 1
  load()
})

onMounted(load)
</script>

<template>
  <section class="comments">
    <header class="head">
      <h2 class="h3">评论</h2>
      <span class="meta num">{{ total }} 条</span>
    </header>

    <div class="editor">
      <div v-if="replyToNickname" class="replying meta">
        回复 @{{ replyToNickname }}
        <button class="link" type="button" @click="cancelReply">取消</button>
      </div>
      <el-input
        v-model="text"
        type="textarea"
        :rows="3"
        maxlength="1000"
        show-word-limit
        :placeholder="placeholder"
      />
      <div class="actions">
        <button class="btn btn--primary" type="button" :disabled="submitting" @click="submit">
          {{ submitting ? '发布中…' : '发布评论' }}
        </button>
      </div>
    </div>

    <p v-if="loading && !items.length" class="meta">评论加载中…</p>
    <p v-else-if="!items.length" class="meta empty">还没有评论，来抢沙发</p>

    <ul v-else class="list">
      <li v-for="comment in items" :key="comment.id" class="item">
        <div class="avatar">{{ (comment.nickname || '旅')[0] }}</div>
        <div class="main">
          <div class="line">
            <span class="name">{{ comment.nickname || '旅行者' }}</span>
            <span class="meta num">{{ formatDate(comment.createdAt) }}</span>
          </div>
          <p class="content">{{ comment.content }}</p>
          <div class="ops">
            <button class="link" type="button" @click="startReply(comment)">回复</button>
            <button v-if="canDelete(comment)" class="link danger" type="button" @click="remove(comment)">
              删除
            </button>
          </div>

          <ul v-if="comment.replies?.length" class="replies">
            <li v-for="reply in comment.replies" :key="reply.id" class="reply">
              <span class="name">{{ reply.nickname || '旅行者' }}</span>
              <span v-if="reply.replyToNickname" class="meta"> 回复 @{{ reply.replyToNickname }}</span>
              <span class="content inline">：{{ reply.content }}</span>
              <span class="meta num time">{{ formatDate(reply.createdAt) }}</span>
              <button class="link" type="button" @click="startReply(reply)">回复</button>
              <button v-if="canDelete(reply)" class="link danger" type="button" @click="remove(reply)">
                删除
              </button>
            </li>
          </ul>
        </div>
      </li>
    </ul>

    <PagerBar :page="page" :page-count="pageCount" :total="total" @change="goPage" />
  </section>
</template>

<style scoped>
.comments {
  margin-top: var(--sp-7);
}

.head {
  display: flex;
  align-items: baseline;
  gap: var(--sp-2);
  margin-bottom: var(--sp-4);
}

.editor {
  background: var(--surface);
  border-radius: var(--r-card);
  box-shadow: var(--shadow-1);
  padding: var(--sp-4);
}

.replying {
  margin-bottom: var(--sp-2);
}

.actions {
  display: flex;
  justify-content: flex-end;
  margin-top: var(--sp-3);
}

.empty {
  padding: var(--sp-6) 0;
}

.list {
  list-style: none;
  padding: 0;
  margin: var(--sp-5) 0 0;
  display: flex;
  flex-direction: column;
  gap: var(--sp-4);
}

.item {
  display: flex;
  gap: var(--sp-3);
}

.avatar {
  width: 34px;
  height: 34px;
  flex-shrink: 0;
  border-radius: 50%;
  background: var(--fill-dark);
  color: var(--ink-inverse);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 13px;
}

.main {
  flex: 1;
  min-width: 0;
}

.line {
  display: flex;
  align-items: baseline;
  gap: var(--sp-2);
}

.name {
  font-size: 12.5px;
  font-weight: 600;
}

.content {
  margin-top: 2px;
  white-space: pre-wrap;
  word-break: break-word;
}

.content.inline {
  display: inline;
  margin-top: 0;
}

.ops {
  display: flex;
  gap: var(--sp-3);
  margin-top: var(--sp-1);
}

.link {
  font-size: 12px;
  color: var(--accent);
  padding: 0;
}

.link.danger {
  color: #c0392b;
}

.replies {
  list-style: none;
  margin: var(--sp-2) 0 0;
  padding: var(--sp-2) var(--sp-3);
  background: var(--surface-muted);
  border-radius: var(--r-md);
  display: flex;
  flex-direction: column;
  gap: var(--sp-1);
}

.reply {
  font-size: 12.5px;
  line-height: 20px;
}

.time {
  margin-left: var(--sp-2);
}
</style>
