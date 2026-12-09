import http from '@/api/http'

export function fetchCategories() {
  return http.get('/poi/categories')
}

export function searchPois(params) {
  return http.get('/poi/search', { params })
}

export function fetchPoiDetail(id) {
  return http.get(`/poi/${id}`)
}

export function fetchNearby(id, params = {}) {
  return http.get(`/poi/${id}/nearby`, { params })
}

/** 当前用户对该 POI 的收藏/评分状态；未登录时调用会被拒绝，调用方需先判断登录态 */
export function fetchPoiState(id) {
  return http.get(`/poi/${id}/state`, { silent: true })
}

export function addFavorite(id) {
  return http.post(`/user/favorites/${id}`)
}

export function removeFavorite(id) {
  return http.delete(`/user/favorites/${id}`)
}

export function ratePoi(id, score) {
  return http.post(`/user/ratings/${id}`, null, { params: { score } })
}

/** 撤销评分，返回是否真的删除了记录 */
export function revokePoiRating(id) {
  return http.delete(`/user/ratings/${id}`, { silent: true })
}
