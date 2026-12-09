import http from '@/api/http'

/** 帖子列表：sort=latest|hot，keyword 走后端 ES 检索 */
export function fetchPosts(params) {
  return http.get('/community/posts', { params })
}

export function fetchPost(id) {
  return http.get(`/community/posts/${id}`)
}

export function createPost(data) {
  return http.post('/community/posts', data)
}

export function updatePost(id, data) {
  return http.put(`/community/posts/${id}`, data)
}

export function deletePost(id) {
  return http.delete(`/community/posts/${id}`)
}

export function likePost(id) {
  return http.post(`/community/posts/${id}/like`)
}

export function unlikePost(id) {
  return http.delete(`/community/posts/${id}/like`)
}

/** target: 'post' | 'poi' */
function commentPath(target, id) {
  return target === 'poi' ? `/poi/${id}/comments` : `/community/posts/${id}/comments`
}

export function fetchComments(target, id, params) {
  return http.get(commentPath(target, id), { params })
}

export function createComment(target, id, data) {
  return http.post(commentPath(target, id), data)
}

export function deleteComment(id) {
  return http.delete(`/comments/${id}`)
}

/** POI 详情页的相关游记 */
export function fetchPoiPosts(id, params = {}) {
  return http.get(`/poi/${id}/posts`, { params })
}

/** 多图上传，files 为 File 数组，返回图片 URL 数组 */
export async function uploadImages(files) {
  const form = new FormData()
  files.forEach((file) => form.append('files', file))
  const res = await http.post('/community/images', form, { timeout: 60000 })
  return res.data || []
}
