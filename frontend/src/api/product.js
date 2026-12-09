import http from '@/api/http'

/** 在售商品列表，type 可为 UNLOCK / TICKET / PACKAGE */
export function fetchProducts(params) {
  return http.get('/products', { params })
}

export function fetchProduct(id) {
  return http.get(`/products/${id}`)
}
