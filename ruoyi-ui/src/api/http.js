/**
 * 极简 axios 封装：复用现有 admin token（localStorage 'Admin-Token'），不新造鉴权。
 *
 * 统一把后端失败体（D0 信封 {schemaVersion, ok:false, error:{code,message}} 或 R{code,msg}）
 * 归一成 { ok:false, code, message, httpStatus }，视图据此显示错误码而不是假数据。
 */
import axios from 'axios'

const TOKEN_KEY = 'Admin-Token'

export function currentToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

const client = axios.create({ timeout: 10000 })

client.interceptors.request.use((config) => {
  const token = currentToken()
  if (token) {
    config.headers = { ...config.headers, Authorization: `Bearer ${token}` }
  }
  return config
})

export function normalizeError(error) {
  const response = error?.response
  if (!response) {
    return { ok: false, code: 'NETWORK_ERROR', message: String(error?.message || error), httpStatus: 0 }
  }
  const body = response.data || {}
  const d0 = body.error || {}
  const code = d0.code || (body.code && String(body.code)) || `HTTP_${response.status}`
  const message = d0.message || body.msg || response.statusText || '请求失败'
  return { ok: false, code, message, httpStatus: response.status }
}

/** 后端可能用 HTTP 200 + body.code 表达失败（通用 R 壳），这里统一识别。 */
function failureOfBody(body) {
  if (!body || typeof body !== 'object') {
    return null
  }
  const d0 = body.error
  if (d0 && d0.code) {
    return { ok: false, code: String(d0.code), message: d0.message || '请求失败', httpStatus: 200 }
  }
  if (body.ok === false) {
    return { ok: false, code: String(body.code || 'NOT_OK'), message: body.msg || '请求失败', httpStatus: 200 }
  }
  if (typeof body.code === 'number' && body.code !== 0 && body.code !== 200) {
    return { ok: false, code: String(body.code), message: body.msg || '请求失败', httpStatus: 200 }
  }
  return null
}

export async function postJson(url, payload) {
  try {
    const { data } = await client.post(url, payload)
    const failure = failureOfBody(data)
    return failure || { ok: true, body: data }
  } catch (error) {
    return normalizeError(error)
  }
}

export async function getJson(url, params) {
  try {
    const { data } = await client.get(url, { params })
    const failure = failureOfBody(data)
    return failure || { ok: true, body: data }
  } catch (error) {
    return normalizeError(error)
  }
}