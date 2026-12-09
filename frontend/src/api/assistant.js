import http, { TOKEN_KEY } from '@/api/http'

/** 模型最长等待 6 秒，请求层再留 2 秒余量 */
export function parseIntent(text, lng, lat) {
  return http.post('/assistant/parse', { text, lng, lat }, { silent: true, timeout: 10000 })
}

/** 读取 SSE 流；返回是否收到事件 */
async function readSse(response, handlers) {
  if (!response.ok || !response.body) {
    throw new Error('流式接口不可用')
  }
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let received = false
  const dispatch = (block) => {
    let event = 'message'
    const data = []
    block.split('\n').forEach((line) => {
      if (line.startsWith('event:')) event = line.slice(6).trim()
      else if (line.startsWith('data:')) data.push(line.slice(5).trim())
    })
    if (!data.length) return
    let payload = data.join('\n')
    try {
      payload = JSON.parse(payload)
    } catch {
      // 非 JSON 事件按纯文本处理
    }
    received = true
    handlers[event]?.(payload)
  }
  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buffer = (buffer + decoder.decode(value, { stream: true })).replace(/\r\n/g, '\n')
    let index = buffer.indexOf('\n\n')
    while (index >= 0) {
      dispatch(buffer.slice(0, index))
      buffer = buffer.slice(index + 2)
      index = buffer.indexOf('\n\n')
    }
  }
  return received
}

/**
 * 长对话（SSE）：meta → stage → delta → card → done。
 * EventSource 不能带 Authorization 头，这里用 fetch 读流。
 */
export function chatStream({ conversationId, text, lng, lat, itineraryId }, handlers = {}) {
  const token = localStorage.getItem(TOKEN_KEY)
  return fetch('/api/assistant/chat/stream', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: JSON.stringify({ conversationId, text, lng, lat, itineraryId }),
    cache: 'no-store',
  }).then((response) => readSse(response, handlers))
}

export function fetchConversations() {
  return http.get('/assistant/conversations', { silent: true })
}

export function fetchConversationMessages(id) {
  return http.get(`/assistant/conversations/${id}/messages`, { silent: true })
}

export function deleteConversation(id) {
  return http.delete(`/assistant/conversations/${id}`, { silent: true })
}

export function explainItinerary(itineraryId, day) {
  return http.post('/assistant/explain', { itineraryId, day }, { silent: true })
}

/**
 * SSE 分段讲解：overview → day* → tradeoff* → done。
 * 返回是否收到任何事件；调用方在失败时退回一次性接口。
 */
export async function explainItineraryStream(itineraryId, handlers = {}) {
  const token = localStorage.getItem(TOKEN_KEY)
  const response = await fetch(
    `/api/assistant/explain/stream?itineraryId=${encodeURIComponent(itineraryId)}`,
    {
      headers: token ? { Authorization: `Bearer ${token}` } : {},
      cache: 'no-store',
    },
  )
  return readSse(response, handlers)
}

/** 预览讲解：数据来自 Redis 中的预览快照，保存前也能查看排程依据 */
export function explainPreview(previewId) {
  return http.get(`/assistant/explain/preview?previewId=${encodeURIComponent(previewId)}`, {
    silent: true,
  })
}

/** 预览讲解 SSE，事件与已保存行程一致 */
export async function explainPreviewStream(previewId, handlers = {}) {
  const token = localStorage.getItem(TOKEN_KEY)
  const response = await fetch(
    `/api/assistant/explain/preview/stream?previewId=${encodeURIComponent(previewId)}`,
    {
      headers: token ? { Authorization: `Bearer ${token}` } : {},
      cache: 'no-store',
    },
  )
  return readSse(response, handlers)
}

export function adjustItinerary(itineraryId, text, confirmed = false) {  return http.post('/assistant/itinerary/adjust', { itineraryId, text, confirmed }, { silent: true, timeout: 15000 })
}
