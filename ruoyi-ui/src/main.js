import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import App from './App.vue'
import router from './router'
import { saveToken } from './api/http'

// 一次性注入：/agent/data-audit?token=xxx 会把 token 写入 localStorage 并清掉地址栏参数。
// 仅用于本机/截图自动化；生产请走页面登录或用输入框写入。
const params = new URLSearchParams(window.location.search)
const injected = params.get('token')
if (injected) {
  saveToken(injected, params.get('clientid') || undefined)
  params.delete('token')
  params.delete('clientid')
  const query = params.toString()
  window.history.replaceState({}, '', window.location.pathname + (query ? `?${query}` : '') + window.location.hash)
}

createApp(App).use(router).use(ElementPlus).mount('#app')