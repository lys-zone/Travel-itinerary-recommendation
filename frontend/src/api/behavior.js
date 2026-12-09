import http from '@/api/http'

/** 单条行为事件；埋点失败不应打断用户操作，统一走静默请求 */
export function reportEvent(payload) {
  return http.post('/behavior/event', payload, { silent: true })
}

/** 批量行为事件：一屏曝光合成一个请求，减少请求数 */
export function reportEvents(events) {
  return http.post('/behavior/events', events, { silent: true })
}
