import { reportEvent, reportEvents } from '@/api/behavior'
import { useAuthStore } from '@/stores/auth'

/**
 * 前端行为埋点。
 * 1) 只对已登录用户上报：埋点接口需要身份，游客请求会 401；
 * 2) 全部静默失败，不影响浏览与操作；
 * 3) 曝光按「场景 + requestId/页码 + POI 组合」去重，避免重复挂载或热更新造成重复计数。
 */
const MAX_KEYS = 300
const sentImpressions = new Set()

function enabled() {
  return useAuthStore().isLoggedIn
}

function remember(key) {
  if (sentImpressions.size >= MAX_KEYS) {
    sentImpressions.clear()
  }
  sentImpressions.add(key)
}

/**
 * 列表曝光上报。
 * @param {Array<{id: number}>} items 当前屏的 POI 列表
 * @param {{scene: string, requestId?: string, page?: number, extra?: object}} options
 */
export function trackImpressions(items, { scene, requestId, page = 1, extra = {} }) {
  if (!items?.length || !enabled()) return
  const key = `${scene}:${requestId || '-'}:${page}:${items.map((item) => item.id).join(',')}`
  if (sentImpressions.has(key)) return
  remember(key)
  const events = items.map((item, index) => ({
    poiId: item.id,
    type: 'impression',
    requestId: requestId || undefined,
    context: { scene, page, position: index + 1, ...extra },
  }))
  reportEvents(events).catch(() => {})
}

/** 卡片点击：requestId 用于把点击归因到对应的推荐请求（rec_log） */
export function trackClick(poiId, { scene, requestId, position, extra = {} }) {
  if (!poiId || !enabled()) return
  reportEvent({
    poiId,
    type: 'click',
    requestId: requestId || undefined,
    context: { scene, position, ...extra },
  }).catch(() => {})
}

/** 详情页「加入行程」：表示用户把该地点带进了行程规划 */
export function trackPlanAdd(poiId, { from, requestId, extra = {} } = {}) {
  if (!poiId || !enabled()) return
  reportEvent({
    poiId,
    type: 'plan_add',
    requestId: requestId || undefined,
    context: { scene: 'detail', from, ...extra },
  }).catch(() => {})
}

/** 详情页浏览：用于详情 PV，来源页面与推荐请求号可选 */
export function trackDetail(poiId, { requestId, from, extra = {} } = {}) {
  if (!poiId || !enabled()) return
  reportEvent({
    poiId,
    type: 'detail',
    requestId: requestId || undefined,
    context: { scene: 'detail', from, ...extra },
  }).catch(() => {})
}
