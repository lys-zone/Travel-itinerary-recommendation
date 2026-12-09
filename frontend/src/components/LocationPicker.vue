<script setup>
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { START_PRESETS, useLocationStore } from '@/stores/location'
import { useAuthStore } from '@/stores/auth'
import { searchPois } from '@/api/poi'
import { geocodeAddress } from '@/api/location'
import { saveStartPoint } from '@/api/user'

const location = useLocationStore()
const auth = useAuthStore()

const visible = ref(false)
const keyword = ref('')
const results = ref([])
const hint = ref('')
const busy = ref(false)
const locating = ref(false)

watch(visible, (open) => {
  if (open) {
    keyword.value = ''
    results.value = []
    hint.value = ''
  }
})

/** 先在本机生效，再尽力同步到账号；失败不阻断本次使用 */
async function syncToAccount(point) {
  if (!auth.isLoggedIn) return
  try {
    const res = await saveStartPoint({
      source: point.source,
      key: point.key || null,
      name: point.name,
      lng: point.lng,
      lat: point.lat,
    })
    auth.applyProfile(res.data)
  } catch {
    ElMessage.warning('已在本机生效，但同步到账号失败')
  }
}

async function pickPreset(preset) {
  location.applyPreset(preset.key)
  visible.value = false
  await syncToAccount({
    source: 'preset',
    key: preset.key,
    name: preset.name,
    lng: preset.lng,
    lat: preset.lat,
  })
}

async function pickPoi(poi) {
  const point = {
    source: 'poi',
    name: poi.name,
    lng: Number(poi.lng),
    lat: Number(poi.lat),
  }
  if (!point.name || !Number.isFinite(point.lng) || !Number.isFinite(point.lat)) {
    hint.value = '这个地点缺少坐标，换一个试试'
    return
  }
  location.applyPoint(point)
  visible.value = false
  await syncToAccount(point)
}

async function searchPlace() {
  busy.value = true
  hint.value = ''
  try {
    const res = await searchPois({ keyword: keyword.value.trim() || undefined, size: 6 })
    results.value = res.data?.list || []
    if (!results.value.length) {
      hint.value = '没有找到匹配地点，可以试试「用地址定位」'
    }
  } catch (error) {
    results.value = []
    hint.value = error.message || '搜索失败，请稍后重试'
  } finally {
    busy.value = false
  }
}

async function geocode() {
  const address = keyword.value.trim()
  if (!address) {
    hint.value = '先输入一个地址，例如「杭州东站」'
    return
  }
  if (!auth.isLoggedIn) {
    ElMessage.info('登录后可使用地址定位')
    return
  }
  busy.value = true
  hint.value = ''
  try {
    const res = await geocodeAddress(address)
    const data = res.data
    const point = {
      source: 'address',
      name: data.name || address,
      lng: Number(data.lng),
      lat: Number(data.lat),
    }
    if (!Number.isFinite(point.lng) || !Number.isFinite(point.lat)) {
      hint.value = '地址解析失败，请换个说法'
      return
    }
    location.applyPoint(point)
    visible.value = false
    await syncToAccount(point)
  } catch (error) {
    hint.value = error.message || '地址解析失败，请换个说法'
  } finally {
    busy.value = false
  }
}

function useCurrent() {
  if (!navigator.geolocation) {
    ElMessage.warning('当前浏览器不支持定位')
    return
  }
  locating.value = true
  hint.value = ''
  navigator.geolocation.getCurrentPosition(
    async (position) => {
      locating.value = false
      const point = {
        source: 'geolocation',
        name: '当前位置',
        lng: Number(position.coords.longitude.toFixed(6)),
        lat: Number(position.coords.latitude.toFixed(6)),
      }
      location.applyPoint(point)
      visible.value = false
      await syncToAccount(point)
    },
    (error) => {
      locating.value = false
      hint.value = error.code === 1
        ? '定位权限被拒绝，可搜索地点或输入地址'
        : '定位失败，可搜索地点或输入地址'
    },
    { enableHighAccuracy: false, timeout: 8000, maximumAge: 600000 },
  )
}
</script>

<template>
  <el-popover
    v-model:visible="visible"
    trigger="click"
    placement="bottom-start"
    :width="340"
    popper-class="start-popover"
  >
    <template #reference>
      <button class="start-pill" type="button" :aria-label="`出发地：${location.name}`">
        <span class="start-label">出发地</span>
        <span class="start-name">{{ location.name }}</span>
        <span class="start-caret" aria-hidden="true">⌄</span>
      </button>
    </template>

    <div class="start-panel">
      <button class="locate-btn" type="button" :disabled="locating" @click="useCurrent">
        <span class="locate-icon" aria-hidden="true">◎</span>
        {{ locating ? '定位中…' : '使用当前位置' }}
      </button>

      <div class="start-search">
        <el-input
          v-model="keyword"
          size="small"
          placeholder="搜索地点，或输入详细地址"
          clearable
          @keyup.enter="searchPlace"
        />
        <div class="start-search-btns">
          <button class="link-btn" type="button" :disabled="busy" @click="searchPlace">
            搜索地点
          </button>
          <button class="link-btn" type="button" :disabled="busy" @click="geocode">
            用地址定位
          </button>
        </div>
      </div>

      <p v-if="hint" class="start-hint">{{ hint }}</p>

      <ul v-if="results.length" class="start-results">
        <li v-for="poi in results" :key="poi.id">
          <button class="result-item" type="button" @click="pickPoi(poi)">
            <span class="result-name">{{ poi.name }}</span>
            <span class="result-meta">
              {{ [poi.categoryL2 || poi.categoryL1, poi.adname].filter(Boolean).join(' · ') }}
            </span>
          </button>
        </li>
      </ul>

      <p class="start-divider">常用地点</p>
      <div class="start-list" role="listbox" aria-label="选择出发地">
        <button
          v-for="preset in START_PRESETS"
          :key="preset.key"
          class="start-option"
          :class="{ active: location.source === 'preset' && location.key === preset.key }"
          type="button"
          role="option"
          :aria-selected="location.source === 'preset' && location.key === preset.key"
          @click="pickPreset(preset)"
        >
          {{ preset.name }}
        </button>
      </div>
    </div>
  </el-popover>
</template>

<style scoped>
.start-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  max-width: 240px;
  padding: 0 12px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  font-size: 12.5px;
  color: var(--ink-1);
  transition: background-color var(--dur-fast) var(--ease);
}

.start-pill:hover {
  background: #eaeaea;
}

.start-label {
  color: var(--ink-3);
  flex: none;
}

.start-name {
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.start-caret {
  font-size: 11px;
  color: var(--ink-3);
  flex: none;
}

.start-panel {
  display: grid;
  gap: 10px;
}

.locate-btn {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 10px;
  border-radius: var(--r-sm);
  background: var(--surface-muted);
  font-size: 12.5px;
  color: var(--ink-1);
}

.locate-btn:disabled {
  opacity: 0.6;
}

.locate-icon {
  font-size: 14px;
  color: var(--accent);
}

.start-search {
  display: grid;
  gap: 6px;
}

.start-search-btns {
  display: flex;
  gap: 14px;
  padding-left: 2px;
}

.link-btn {
  font-size: 12px;
  color: var(--accent);
}

.link-btn:disabled {
  opacity: 0.5;
}

.start-hint {
  font-size: 11.5px;
  line-height: 1.5;
  color: #b25e09;
}

.start-results {
  display: grid;
  gap: 2px;
  max-height: 190px;
  overflow-y: auto;
}

.result-item {
  display: grid;
  gap: 1px;
  width: 100%;
  padding: 6px 8px;
  border-radius: var(--r-sm);
  text-align: left;
}

.result-item:hover {
  background: var(--surface-muted);
}

.result-name {
  font-size: 12.5px;
  color: var(--ink-1);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.result-meta {
  font-size: 11px;
  color: var(--ink-3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.start-divider {
  padding-top: 8px;
  border-top: 1px solid var(--line);
  font-size: 11px;
  color: var(--ink-3);
}

.start-list {
  display: grid;
  gap: 2px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.start-option {
  height: 32px;
  padding: 0 10px;
  border-radius: var(--r-sm);
  text-align: left;
  font-size: 12.5px;
  color: var(--ink-1);
  transition: background-color var(--dur-fast) var(--ease);
}

.start-option:hover {
  background: var(--surface-muted);
}

.start-option.active {
  background: var(--surface-muted);
  font-weight: 600;
}
</style>
