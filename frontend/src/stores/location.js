import { defineStore } from 'pinia'

/**
 * 杭州常用出发地预设。
 * 推荐与行程规划共用同一份坐标，避免各页面各写一套写死的西湖坐标。
 */
export const START_PRESETS = [
  { key: 'westlake', name: '西湖', lng: 120.145, lat: 30.245 },
  { key: 'wulin', name: '武林广场', lng: 120.1636, lat: 30.2875 },
  { key: 'east-station', name: '杭州东站', lng: 120.212, lat: 30.291 },
  { key: 'qianjiang', name: '钱江新城', lng: 120.211, lat: 30.247 },
  { key: 'xixi', name: '西溪湿地', lng: 120.07, lat: 30.27 },
  { key: 'airport', name: '萧山机场', lng: 120.434, lat: 30.229 },
]

const STORAGE_KEY = 'travel.startPoint.v2'
const LEGACY_KEY = 'travel.startPoint'
const DEFAULT = START_PRESETS[0]

/** 读取本机保存的出发点；兼容旧的「只存预设 key」格式 */
function readSaved() {
  const raw = localStorage.getItem(STORAGE_KEY)
  if (raw) {
    try {
      const saved = JSON.parse(raw)
      if (saved && saved.name && Number.isFinite(saved.lng) && Number.isFinite(saved.lat)) {
        return saved
      }
    } catch {
      // 旧数据损坏时回退到预设
    }
  }
  const legacy = localStorage.getItem(LEGACY_KEY)
  const preset = START_PRESETS.find((item) => item.key === legacy) || DEFAULT
  return { source: 'preset', key: preset.key, name: preset.name, lng: preset.lng, lat: preset.lat }
}

export const useLocationStore = defineStore('location', {
  state: () => readSaved(),

  getters: {
    isCustom: (state) => state.source !== 'preset',
    preset: (state) => START_PRESETS.find((item) => item.key === state.key) || null,
    start: (state) => ({
      source: state.source,
      key: state.key,
      name: state.name,
      lng: state.lng,
      lat: state.lat,
    }),
  },

  actions: {
    applyPreset(key) {
      const preset = START_PRESETS.find((item) => item.key === key)
      if (!preset) return
      this.$patch({
        source: 'preset',
        key: preset.key,
        name: preset.name,
        lng: preset.lng,
        lat: preset.lat,
      })
      this.persist()
    },

    /** 自定义起点：搜索 POI、浏览器定位或地址解析结果 */
    applyPoint(point) {
      if (!point || !point.name) return
      const lng = Number(point.lng)
      const lat = Number(point.lat)
      if (!Number.isFinite(lng) || !Number.isFinite(lat)) return
      this.$patch({
        source: point.source || 'poi',
        key: '',
        name: point.name,
        lng,
        lat,
      })
      this.persist()
    },

    /** 登录后从账号资料恢复常用出发点（未设置时保持本机值） */
    hydrateFromProfile(profile) {
      if (!profile || !profile.startName) return
      if (profile.startLng == null || profile.startLat == null) return
      const lng = Number(profile.startLng)
      const lat = Number(profile.startLat)
      if (!Number.isFinite(lng) || !Number.isFinite(lat)) return
      this.$patch({
        source: profile.startSource || 'preset',
        key: profile.startKey || '',
        name: profile.startName,
        lng,
        lat,
      })
      this.persist()
    },

    /** 退出登录时回到默认预设，避免把上一个账号的常用地址留在设备上 */
    reset() {
      this.$patch({
        source: 'preset',
        key: DEFAULT.key,
        name: DEFAULT.name,
        lng: DEFAULT.lng,
        lat: DEFAULT.lat,
      })
      this.persist()
    },

    persist() {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(this.start))
      if (this.key) {
        localStorage.setItem(LEGACY_KEY, this.key)
      } else {
        localStorage.removeItem(LEGACY_KEY)
      }
    },
  },
})
