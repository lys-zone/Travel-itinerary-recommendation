import http from '@/api/http'

export function createOrder(data) {
  return http.post('/orders', data)
}

/** 多明细下单：items=[{skuId,quantity}]，整单一个事务 */
export function createOrderBatch(data) {
  return http.post('/orders/batch', data)
}

export function fetchOrders(params) {
  return http.get('/orders', { params })
}

export function fetchOrder(orderNo) {
  return http.get(`/orders/${orderNo}`)
}

export function cancelOrder(orderNo) {
  return http.post(`/orders/${orderNo}/cancel`)
}

export function createPayment(orderNo) {
  return http.post(`/orders/${orderNo}/pay`)
}

export function fetchPayment(paymentNo) {
  return http.get(`/payments/${paymentNo}`)
}

export function mockPaySuccess(paymentNo) {
  return http.post(`/payments/mock/${paymentNo}/success`)
}

export function applyRefund(orderNo, data) {
  return http.post(`/orders/${orderNo}/refund`, data)
}

export function fetchRefund(refundNo) {
  return http.get(`/refunds/${refundNo}`)
}

export function fetchEntitlements() {
  return http.get('/entitlements')
}

export function fetchTickets(params) {
  return http.get('/tickets', { params })
}
