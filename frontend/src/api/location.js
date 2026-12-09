import http from '@/api/http'

/** 地址解析为经纬度（高德地理编码，后端代理） */
export function geocodeAddress(address) {
  return http.get('/location/geocode', { params: { address }, silent: true })
}
