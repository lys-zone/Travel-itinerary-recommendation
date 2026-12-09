<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { createPost, fetchPost, updatePost, uploadImages } from '@/api/community'
import { fetchOrder } from '@/api/order'
import { fetchPoiDetail, searchPois } from '@/api/poi'
import { useAuthStore } from '@/stores/auth'

const MAX_IMAGES = 9
const MAX_IMAGE_SIZE = 5 * 1024 * 1024
const MAX_POIS = 5

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const editingId = computed(() => route.params.id || null)
const isEditing = computed(() => Boolean(editingId.value))

const title = ref('')
const content = ref('')
const images = ref([])
const selectedPois = ref([])
const poiKeyword = ref('')
const poiOptions = ref([])
const searchingPoi = ref(false)
const uploading = ref(false)
const saving = ref(false)
const loading = ref(false)
const fileInput = ref(null)
/** 从订单详情「晒单」进入时关联的订单，通过后端校验后展示已购徽标 */
const verifyOrderId = ref(null)
const orderNotice = ref('')

const canSave = computed(() =>
  Boolean(title.value.trim() && content.value.trim() && !saving.value && !uploading.value),
)

async function loadForEdit() {
  loading.value = true
  try {
    const res = await fetchPost(editingId.value)
    const post = res.data
    if (post.userId !== auth.user?.id) {
      ElMessage.error('只能编辑自己的游记')
      router.replace({ name: 'post-detail', params: { id: post.id } })
      return
    }
    title.value = post.title || ''
    content.value = post.content || ''
    images.value = [...(post.imageUrls || [])]
    selectedPois.value = (post.pois || []).map((poi) => ({
      id: poi.id,
      name: poi.name,
      categoryL1: poi.categoryL1,
    }))
  } catch (error) {
    ElMessage.error(error.status === 404 ? '这篇游记不存在或已删除' : '加载失败')
    router.replace({ name: 'community' })
  } finally {
    loading.value = false
  }
}

/** 从已完成订单进入时预填订单景点，发布后由后端校验并打「已购」标 */
async function loadOrderContext() {
  const orderNo = route.query.orderNo
  if (!orderNo) return
  try {
    const res = await fetchOrder(orderNo)
    const order = res.data
    if (order.status !== 'COMPLETED') {
      ElMessage.warning('仅已完成订单可以晒单')
      return
    }
    const poiIds = [...new Set((order.items || [])
      .map((item) => item.poiId)
      .filter(Boolean))]
    if (!poiIds.length) return
    const details = await Promise.all(poiIds.map((id) => fetchPoiDetail(id)
      .then((r) => r.data?.poi || null)
      .catch(() => null)))
    const chosen = new Set(selectedPois.value.map((poi) => poi.id))
    for (const poi of details) {
      if (!poi || chosen.has(poi.id)) continue
      if (selectedPois.value.length >= MAX_POIS) break
      selectedPois.value.push({ id: poi.id, name: poi.name, categoryL1: poi.categoryL1 })
      chosen.add(poi.id)
    }
    verifyOrderId.value = order.id
    orderNotice.value = '已关联订单，发布后展示「已购」徽标'
  } catch {
    // 订单信息加载失败不阻塞发帖
  }
}

function pickImages() {
  fileInput.value?.click()
}

async function onFiles(event) {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  if (!files.length) return
  if (images.value.length + files.length > MAX_IMAGES) {
    ElMessage.warning(`最多上传 ${MAX_IMAGES} 张图片`)
    return
  }
  const invalid = files.find((file) => !file.type.startsWith('image/') || file.size > MAX_IMAGE_SIZE)
  if (invalid) {
    ElMessage.warning('仅支持图片文件，单张不超过 5MB')
    return
  }
  uploading.value = true
  try {
    const urls = await uploadImages(files)
    images.value.push(...urls)
  } catch {
    // http 层已提示
  } finally {
    uploading.value = false
  }
}

function removeImage(index) {
  images.value.splice(index, 1)
}

async function searchPoiOptions() {
  const keyword = poiKeyword.value.trim()
  if (!keyword) {
    poiOptions.value = []
    return
  }
  searchingPoi.value = true
  try {
    const res = await searchPois({ keyword, page: 1, size: 6 })
    const chosen = new Set(selectedPois.value.map((poi) => poi.id))
    poiOptions.value = (res.data.list || []).filter((poi) => !chosen.has(poi.id))
  } catch {
    poiOptions.value = []
  } finally {
    searchingPoi.value = false
  }
}

function addPoi(poi) {
  if (selectedPois.value.length >= MAX_POIS) {
    ElMessage.warning(`最多关联 ${MAX_POIS} 个地点`)
    return
  }
  selectedPois.value.push({ id: poi.id, name: poi.name, categoryL1: poi.categoryL1 })
  poiOptions.value = poiOptions.value.filter((item) => item.id !== poi.id)
}

function removePoi(id) {
  selectedPois.value = selectedPois.value.filter((poi) => poi.id !== id)
}

async function save() {
  if (!canSave.value) {
    ElMessage.warning('请填写标题和正文')
    return
  }
  saving.value = true
  const payload = {
    title: title.value.trim(),
    content: content.value.trim(),
    imageUrls: [...images.value],
    poiIds: selectedPois.value.map((poi) => poi.id),
  }
  if (verifyOrderId.value) {
    payload.orderId = verifyOrderId.value
  }
  try {
    if (isEditing.value) {
      await updatePost(editingId.value, payload)
      ElMessage.success('已保存')
      router.replace({ name: 'post-detail', params: { id: editingId.value } })
    } else {
      const res = await createPost(payload)
      ElMessage.success('发布成功')
      router.replace({ name: 'post-detail', params: { id: res.data } })
    }
  } catch {
    // http 层已提示
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  if (isEditing.value) {
    loadForEdit()
  } else {
    loadOrderContext()
  }
})
</script>

<template>
  <section class="page editor">
    <header class="head">
      <h1 class="display">{{ isEditing ? '编辑游记' : '发布游记' }}</h1>
      <p class="meta sub">分享路线、心得和踩过的坑，最多 9 张图、关联 5 个地点</p>
      <p v-if="orderNotice" class="order-notice">{{ orderNotice }}</p>
    </header>

    <p v-if="loading" class="meta">加载中…</p>

    <form v-else class="form card" @submit.prevent="save">
      <label class="field">
        <span class="label">标题</span>
        <el-input v-model="title" maxlength="100" show-word-limit placeholder="一句话概括这次旅行" />
      </label>

      <label class="field">
        <span class="label">正文</span>
        <el-input
          v-model="content"
          type="textarea"
          :rows="12"
          maxlength="10000"
          show-word-limit
          placeholder="路线怎么走、哪里值得停留、花了多少钱…"
        />
      </label>

      <div class="field">
        <span class="label">图片（{{ images.length }}/{{ MAX_IMAGES }}）</span>
        <div class="shots">
          <div v-for="(url, index) in images" :key="url" class="shot">
            <img :src="url" alt="" />
            <button class="remove" type="button" aria-label="移除图片" @click="removeImage(index)">×</button>
          </div>
          <button
            v-if="images.length < MAX_IMAGES"
            class="add-shot"
            type="button"
            :disabled="uploading"
            @click="pickImages"
          >
            {{ uploading ? '上传中…' : '+ 添加图片' }}
          </button>
        </div>
        <input
          ref="fileInput"
          type="file"
          accept="image/jpeg,image/png,image/webp"
          multiple
          hidden
          @change="onFiles"
        />
      </div>

      <div class="field">
        <span class="label">关联地点（{{ selectedPois.length }}/{{ MAX_POIS }}）</span>
        <div v-if="selectedPois.length" class="chips">
          <span v-for="poi in selectedPois" :key="poi.id" class="chip">
            {{ poi.name }}
            <button type="button" aria-label="移除地点" @click="removePoi(poi.id)">×</button>
          </span>
        </div>
        <div class="poi-search">
          <el-input
            v-model="poiKeyword"
            clearable
            placeholder="搜索景点、餐厅…"
            @keyup.enter="searchPoiOptions"
            @clear="poiOptions = []"
          />
          <button class="btn btn--ghost" type="button" :disabled="searchingPoi" @click="searchPoiOptions">
            {{ searchingPoi ? '搜索中…' : '搜索' }}
          </button>
        </div>
        <ul v-if="poiOptions.length" class="options">
          <li v-for="poi in poiOptions" :key="poi.id">
            <button type="button" @click="addPoi(poi)">
              <span>{{ poi.name }}</span>
              <span class="meta">{{ poi.categoryL1 }}</span>
            </button>
          </li>
        </ul>
      </div>

      <div class="actions">
        <router-link :to="isEditing ? `/community/${editingId}` : '/community'" class="btn btn--ghost">
          取消
        </router-link>
        <button class="btn btn--primary" type="submit" :disabled="!canSave">
          {{ saving ? '保存中…' : isEditing ? '保存修改' : '发布' }}
        </button>
      </div>
    </form>
  </section>
</template>

<style scoped>
.editor {
  padding-top: var(--sp-6);
  max-width: 860px;
}

.sub {
  margin-top: var(--sp-2);
}

.order-notice {
  margin-top: var(--sp-2);
  font-size: 12.5px;
  color: var(--accent);
}

.form {
  margin-top: var(--sp-5);
  padding: var(--sp-6);
  display: flex;
  flex-direction: column;
  gap: var(--sp-5);
}

.field {
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}

.label {
  font-size: 12.5px;
  font-weight: 600;
}

.shots {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2);
}

.shot {
  position: relative;
  width: 108px;
  height: 108px;
  border-radius: var(--r-md);
  overflow: hidden;
  background: var(--surface-muted);
}

.shot img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.remove {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: rgba(0, 0, 0, 0.55);
  color: #fff;
  line-height: 20px;
  font-size: 14px;
}

.add-shot {
  width: 108px;
  height: 108px;
  border-radius: var(--r-md);
  border: 1px dashed var(--line-strong);
  background: var(--surface-muted);
  color: var(--ink-2);
  font-size: 12px;
}

.chips {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2);
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  line-height: 26px;
  padding: 0 10px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
}

.chip button {
  font-size: 14px;
  line-height: 1;
  color: inherit;
}

.poi-search {
  display: flex;
  gap: var(--sp-2);
}

.options {
  list-style: none;
  margin: 0;
  padding: var(--sp-1);
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--surface);
}

.options button {
  width: 100%;
  display: flex;
  justify-content: space-between;
  gap: var(--sp-3);
  padding: var(--sp-2) var(--sp-3);
  border-radius: var(--r-sm);
  text-align: left;
}

.options button:hover {
  background: var(--surface-muted);
}

.actions {
  display: flex;
  justify-content: flex-end;
  gap: var(--sp-3);
  padding-top: var(--sp-2);
}
</style>
