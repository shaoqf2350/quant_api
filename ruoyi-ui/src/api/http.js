/**
 * 极简 axios 封装：复用现有 admin token（localStorage 'Admin-Token'），不新造鉴权。
 *
 * 后端 Sa-Token 除 Authorization 外还需要 clientid 头（多端登录校验），
 * 因此这里固定带上 PC 端 clientId；两者都来自既有后台，不是新契约。
 *
 * 统一把后端失败体（{code,msg} 或 D0 信封 {schemaVersion,ok:false,error:{code,message}}）
 * 归一成 { ok:false, code, message, httpStatus }，视图据此显示错误码而不是假数据。
 */
import axios from 'axios'

export const TOKEN_KEY = 'Admin-Token'
export const CLIENT_KEY = 'Admin-ClientId'
const DEFAULT_CLIENT_ID = 'e5cd7e4891bf95d1d19206ce24a7b32e'

export function currentToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function saveToken(token, clientId) {
  if (token) {
    localStorage.setItem(TOKEN_KEY, token)
  }
  if (clientId) {
    localStorage.setItem(CLIENT_KEY, clientId)
  }
}

function currentClientId() {
  return localStorage.getItem(CLIENT_KEY) || DEFAULT_CLIENT_ID
}

const client = axios.create({ timeout: 30000 })

client.interceptors.request.use((config) => {
  const token = currentToken()
  const headers = { ...config.headers, clientid: currentClientId() }
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  config.headers = headers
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

/** 登录并写入 token；返回 {ok} 或错误对象。 */
export async function login(username, password) {
  const result = await postJson('/auth/login', {
    clientId: DEFAULT_CLIENT_ID,
    grantType: 'password',
    username,
    password
  })
  if (!result.ok) {
    return result
  }
  const token = result.body?.data?.access_token
  if (!token) {
    return { ok: false, code: 'NO_TOKEN', message: '登录响应未返回 access_token' }
  }
  saveToken(token, DEFAULT_CLIENT_ID)
  return { ok: true }
}