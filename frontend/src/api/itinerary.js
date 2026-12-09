import http from '@/api/http'

/**
 * 生成行程：ALNS 通常 3–8 秒，单独放宽超时；
 * 错误（409 生成中 / 429 繁忙 / 422 无可用景点 / 503 算法不可用）由页面就地展示。
 */
export function planItinerary(payload) {
  return http.post('/itinerary/plan', payload, { silent: true, timeout: 30000 })
}

/** 我的行程（分页摘要，按生成时间倒序） */
export function fetchItineraries(params) {
  return http.get('/itinerary/list', { params })
}

/** 保存预览结果：previewId 由 /plan（preview=true）返回 */
export function saveItineraryPreview(payload) {
  return http.post('/itinerary/save', payload, { silent: true, timeout: 15000 })
}

/** 重命名：只改标题，不重算 */
export function renameItinerary(id, title) {
  return http.put(`/itinerary/${id}/title`, { title }, { silent: true })
}

/** 复制行程，返回新行程 ID */
export function copyItinerary(id) {
  return http.post(`/itinerary/${id}/copy`, null, { silent: true })
}

export function fetchItineraryDetail(id) {
  return http.get(`/itinerary/${id}`)
}

/** 行程关联商品：按行程内景点汇总在售门票与套餐 */
export function fetchItineraryRelatedProducts(id) {
  return http.get(`/itinerary/${id}/related-products`, { silent: true })
}

/** 匿名分享页的行程关联商品 */
export function fetchSharedItineraryRelatedProducts(token) {
  return http.get(`/share/itinerary/${encodeURIComponent(token)}/related-products`, { silent: true })
}

/** 替换行程内单个站点：保留停留时长，重算当天交通与总览 */
export function replaceItineraryItem(id, itemId, poiId) {
  return http.post(`/itinerary/${id}/items/${itemId}/replace`, { poiId }, { silent: true })
}

/** 设置/取消条目为必去点：同步行程参数，重新规划时仍带上 */
export function lockItineraryItem(id, itemId, locked) {
  return http.put(`/itinerary/${id}/items/${itemId}/lock`, { locked }, { silent: true })
}

/** 手动添加点位：默认插到当天住宿前，可指定插到某条之后 */
export function addItineraryItem(id, dayIndex, poiId, afterItemId = null) {
  const payload = { dayIndex, poiId }
  if (afterItemId != null) payload.afterItemId = afterItemId
  return http.post(`/itinerary/${id}/items`, payload, { silent: true })
}

/** 删除单个站点：住宿不可删，必去点会同步移出参数 */
export function deleteItineraryItem(id, itemId) {
  return http.delete(`/itinerary/${id}/items/${itemId}`, { silent: true })
}

/** 调整某天顺序：提交当天全部可移动条目 ID */
export function orderItineraryDay(id, dayIndex, itemIds) {
  return http.put(`/itinerary/${id}/days/${dayIndex}/order`, { itemIds }, { silent: true })
}

/** 加一天：afterDayIndex 为空或等于当前天数时追加到末尾；lodgingPoiId 可指定新一晚酒店 */
export function addItineraryDay(id, withLodging = true, afterDayIndex = null, lodgingPoiId = null) {
  const payload = { withLodging }
  if (afterDayIndex != null) payload.afterDayIndex = afterDayIndex
  if (lodgingPoiId != null) payload.lodgingPoiId = lodgingPoiId
  return http.post(`/itinerary/${id}/days`, payload, { silent: true })
}

/** 删除某一天：force=true 时连同当天全部点位一起删除 */
export function deleteItineraryDay(id, dayIndex, force = false) {
  return http.delete(`/itinerary/${id}/days/${dayIndex}${force ? '?force=true' : ''}`, { silent: true })
}

/** 调整住宿入住时间 */
export function updateItineraryLodgingTime(id, itemId, arriveTime) {
  return http.put(`/itinerary/${id}/items/${itemId}/time`, { arriveTime }, { silent: true })
}

/** 清空某天的景点与餐饮（保留住宿与必去点） */
export function clearItineraryDay(id, dayIndex) {
  return http.post(`/itinerary/${id}/days/${dayIndex}/clear`, {}, { silent: true })
}

/** 跨天移动点位 */
export function moveItineraryItem(id, itemId, targetDayIndex) {
  return http.post(`/itinerary/${id}/items/${itemId}/move`, { targetDayIndex }, { silent: true })
}

/** 修改单段交通方式，后端按距离估算时长与费用并顺延当天时刻 */
export function updateItineraryTravelMode(id, itemId, travelMode) {
  return http.put(`/itinerary/${id}/items/${itemId}/travel-mode`, { travelMode }, { silent: true })
}

/** 撤销最近 N 步手动编辑（默认 1 步）：后端保留 10 分钟内的快照 */
export function undoItineraryEdit(id, steps = 1) {
  return http.post(`/itinerary/${id}/undo`, {}, { params: { steps }, silent: true })
}

/** 撤销历史：最近 8 步的描述与剩余有效期 */
export function fetchItineraryUndoHistory(id) {
  return http.get(`/itinerary/${id}/undo/history`, { silent: true })
}

/** 修改站点停留时长并重算当天时刻 */
export function updateItineraryItemStay(id, itemId, stayMinutes) {
  return http.put(`/itinerary/${id}/items/${itemId}/stay`, { stayMinutes }, { silent: true })
}

/** 行程日期内的天气与穿衣提示；失败静默隐藏 */
export function fetchItineraryWeather(id) {
  return http.get(`/itinerary/${id}/weather`, { silent: true })
}

/** 预览行程天气（未保存，基于 Redis 预览快照） */
export function fetchPreviewWeather(previewId) {
  return http.get(`/itinerary/weather/preview?previewId=${encodeURIComponent(previewId)}`, {
    silent: true,
  })
}

/** 下载本人行程 PDF（返回 Blob） */
export function fetchItineraryPdf(id) {
  return http.get(`/itinerary/${id}/pdf`, { responseType: 'blob', silent: true })
}

/** 匿名分享页下载 PDF（返回 Blob） */
export function fetchSharedItineraryPdf(token) {
  return http.get(`/share/${token}/pdf`, { responseType: 'blob', silent: true })
}

export function deleteItinerary(id, options = {}) {
  return http.delete(`/itinerary/${id}`, options)
}

/** 生成分享链接（已分享则原样返回，幂等） */
export function shareItinerary(id) {
  return http.post(`/itinerary/${id}/share`, null, { silent: true })
}

/** 取消分享：旧链接立即失效 */
export function revokeItineraryShare(id) {
  return http.delete(`/itinerary/${id}/share`, { silent: true })
}

/** 匿名只读分享（不含画像与参数快照） */
export function fetchSharedItinerary(token) {
  return http.get(`/share/itinerary/${encodeURIComponent(token)}`)
}
