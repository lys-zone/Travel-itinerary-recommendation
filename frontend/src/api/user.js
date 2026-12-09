import http from '@/api/http'

export function fetchProfile() {
  return http.get('/user/profile')
}

/** 更新昵称与头像，成功后返回最新资料 */
export function updateProfile(payload) {
  return http.put('/user/profile', payload, { silent: true })
}

/** 兴趣画像整体覆盖保存，成功后返回最新画像 */
export function saveInterest(payload) {
  return http.put('/user/interest', payload, { silent: true })
}

/** 保存常用出发点（预设/POI/定位/地址），成功后返回最新资料 */
export function saveStartPoint(payload) {
  return http.put('/user/start-point', payload, { silent: true })
}

export function fetchFavorites(params) {
  return http.get('/user/favorites', { params })
}

/** 批量取消收藏，返回实际删除条数 */
export function removeFavoritesBatch(poiIds) {
  return http.post('/user/favorites/batch-remove', { poiIds }, { silent: true })
}

export function fetchRatings(params) {
  return http.get('/user/ratings', { params })
}
