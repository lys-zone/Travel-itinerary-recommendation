/**
 * 高德 JS API 2.0 加载与路径规划。
 *
 * - 没配 Key 时不加载任何脚本，页面保持原样（地图组件自行隐藏）
 * - Key 与安全密钥都是构建期变量，由 docker build args 注入
 * - 路径规划失败/超时一律返回 null，调用方用直线兜底，不阻塞页面
 */
const KEY = import.meta.env.VITE_AMAP_JS_KEY
const SECURITY_CODE = import.meta.env.VITE_AMAP_SECURITY_CODE

const ROUTE_TIMEOUT = 6000
const routeCache = new Map()
const services = {}

let loader = null
// 高德的路径规划实例不支持并发调用，统一串行排队
let queue = Promise.resolve()

/** 是否配置了 JS API Key */
export function amapEnabled() {
  return Boolean(KEY)
}

export function loadAmap() {
  if (window.AMap) return Promise.resolve(window.AMap)
  if (!KEY) return Promise.reject(new Error('AMAP_KEY_MISSING'))
  if (loader) return loader
  if (SECURITY_CODE) {
    window._AMapSecurityConfig = { securityJsCode: SECURITY_CODE }
  }
  loader = new Promise((resolve, reject) => {
    const script = document.createElement('script')
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${encodeURIComponent(KEY)}`
    script.async = true
    script.onload = () =>
      window.AMap ? resolve(window.AMap) : reject(new Error('AMAP_UNAVAILABLE'))
    script.onerror = () => reject(new Error('AMAP_LOAD_FAILED'))
    document.head.appendChild(script)
  }).catch((error) => {
    loader = null // 允许下次重试
    throw error
  })
  return loader
}

function getService(AMap, mode) {
  if (services[mode] !== undefined) return services[mode]
  try {
    services[mode] =
      mode === 'walk'
        ? new AMap.Walking({ hideMarkers: true })
        : new AMap.Driving({ hideMarkers: true, policy: AMap.DrivingPolicy?.LEAST_TIME })
  } catch {
    services[mode] = null
  }
  return services[mode]
}

function extractPath(result) {
  const route = result?.routes?.[0]
  if (!route?.steps?.length) return null
  const path = []
  for (const step of route.steps) {
    for (const point of step.path || []) {
      const lng = typeof point.getLng === 'function' ? point.getLng() : point[0]
      const lat = typeof point.getLat === 'function' ? point.getLat() : point[1]
      if (Number.isFinite(Number(lng)) && Number.isFinite(Number(lat))) {
        path.push([Number(lng), Number(lat)])
      }
    }
  }
  return path.length > 1 ? path : null
}

function searchOnce(service, AMap, from, to) {
  return new Promise((resolve) => {
    let settled = false
    const timer = setTimeout(() => {
      if (settled) return
      settled = true
      resolve(null)
    }, ROUTE_TIMEOUT)
    const finish = (path) => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      resolve(path)
    }
    try {
      service.search(
        new AMap.LngLat(from.lng, from.lat),
        new AMap.LngLat(to.lng, to.lat),
        (status, result) => finish(status === 'complete' ? extractPath(result) : null),
      )
    } catch {
      finish(null)
    }
  })
}

/**
 * 取一段真实路网路径；步行/驾车返回 [[lng, lat], ...]，其余（公交、未知）返回 null。
 * 结果按起终点缓存，同一天重复渲染不会重复消耗配额。
 */
export function fetchRoutePath(AMap, mode, from, to) {
  if (mode !== 'walk' && mode !== 'driving') return Promise.resolve(null)
  const cacheKey = `${mode}:${from.lng},${from.lat};${to.lng},${to.lat}`
  if (routeCache.has(cacheKey)) return Promise.resolve(routeCache.get(cacheKey))

  const task = async () => {
    await new Promise((resolve) => {
      if (mode === 'walk' && AMap.Walking) return resolve()
      if (mode !== 'walk' && AMap.Driving) return resolve()
      AMap.plugin([mode === 'walk' ? 'AMap.Walking' : 'AMap.Driving'], () => resolve())
    })
    const service = getService(AMap, mode)
    if (!service) return null
    return searchOnce(service, AMap, from, to)
  }

  const result = queue.then(task, task)
  queue = result.then(
    () => undefined,
    () => undefined,
  )
  return result.then((path) => {
    if (path) routeCache.set(cacheKey, path)
    return path
  })
}
