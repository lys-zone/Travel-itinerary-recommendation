import http from '@/api/http'

/** 站内通知，全部接口需要登录 */

export function fetchNotifications(params) {
  return http.get('/community/notifications', { params })
}

export function fetchUnreadCount() {
  return http.get('/community/notifications/unread-count')
}

export function markNotificationRead(id) {
  return http.post(`/community/notifications/${id}/read`)
}

export function markAllNotificationsRead() {
  return http.post('/community/notifications/read-all')
}
