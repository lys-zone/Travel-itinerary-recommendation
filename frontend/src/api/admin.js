import http from '@/api/http'

/** 管理端交易只读查询，鉴权由后端 /api/admin/** 统一要求 ADMIN */

export function fetchAdminOrders(params) {
  return http.get('/admin/orders', { params })
}

export function fetchAdminPayments(params) {
  return http.get('/admin/payments', { params })
}

export function fetchAdminRefunds(params) {
  return http.get('/admin/refunds', { params })
}

export function fetchAdminTickets(params) {
  return http.get('/admin/tickets', { params })
}

export function runReconciliation(params) {
  return http.post('/admin/reconciliation/run', null, { params })
}

export function fetchReconciliation(batchId) {
  return http.get(`/admin/reconciliation/${batchId}`)
}
