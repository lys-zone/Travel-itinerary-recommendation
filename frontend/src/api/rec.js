import http from '@/api/http'

/**
 * 首页推荐。
 * exclude 用于「换一批」：把已展示过的 id 回传后端排除，保证换出来的是新内容。
 * category 为空时走全站推荐，传值时只在该一级类别内推荐（仍保留个性化排序与归因）。
 * indexes: null 让 axios 序列化成 exclude=1&exclude=2，匹配 Spring 的 List 绑定。
 */
export function fetchHome({ lng, lat, limit = 9, openNow = false, exclude = [], category }) {
  return http.get('/rec/home', {
    params: {
      lng,
      lat,
      limit,
      openNow,
      category: category || undefined,
      exclude: exclude.length ? exclude : undefined,
    },
    paramsSerializer: { indexes: null },
  })
}
