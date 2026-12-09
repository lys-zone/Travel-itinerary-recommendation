/** 后端金额统一以分为单位，前端展示统一转元 */
export function yuan(cent) {
  return ((Number(cent) || 0) / 100).toFixed(2)
}
