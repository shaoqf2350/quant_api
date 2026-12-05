<template>
  <el-container class="app-shell">
    <el-header class="app-header">
      <span class="app-title">QuantPF 数据审计 / 监控</span>
      <nav class="app-nav">
        <router-link to="/agent/data-audit">数据审核</router-link>
        <router-link to="/agent/data-monitor">数据监控</router-link>
      </nav>
      <span class="app-token" :class="{ missing: !loggedIn }">
        {{ loggedIn ? 'token 已注入' : '未登录 / 未注入 token' }}
      </span>
    </el-header>
    <el-main>
      <el-card v-if="!loggedIn" shadow="never" class="login-card">
        <template #header>登录或以 token 注入（复用现有 admin 鉴权，不新造）</template>
        <el-form :inline="true" @submit.prevent>
          <el-form-item label="用户名">
            <el-input v-model="username" style="width: 140px" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="password" type="password" show-password style="width: 160px" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="busy" @click="doLogin">登录</el-button>
          </el-form-item>
        </el-form>
        <el-form :inline="true" @submit.prevent>
          <el-form-item label="或粘贴 token">
            <el-input v-model="manualToken" style="width: 420px" placeholder="access_token" />
          </el-form-item>
          <el-form-item>
            <el-button :loading="busy" @click="applyToken">写入并刷新</el-button>
          </el-form-item>
        </el-form>
        <el-alert v-if="loginError" :title="`登录失败：${loginError.code}`" :description="loginError.message"
                  type="warning" :closable="false" show-icon />
      </el-card>
      <router-view :key="viewKey" />
    </el-main>
  </el-container>
</template>

<script setup>
import { ref } from 'vue'
import { currentToken, login, saveToken } from '@/api/http'

const loggedIn = ref(Boolean(currentToken()))
const username = ref('admin')
const password = ref('')
const manualToken = ref('')
const busy = ref(false)
const loginError = ref(null)
const viewKey = ref(0)

async function doLogin() {
  busy.value = true
  loginError.value = null
  const result = await login(username.value, password.value)
  busy.value = false
  if (!result.ok) {
    loginError.value = { code: result.code, message: result.message }
    return
  }
  loggedIn.value = true
  viewKey.value += 1
}

function applyToken() {
  if (!manualToken.value.trim()) {
    loginError.value = { code: 'EMPTY', message: 'token 为空' }
    return
  }
  saveToken(manualToken.value.trim())
  loggedIn.value = true
  viewKey.value += 1
}
</script>

<style>
body { margin: 0; font-family: -apple-system, "Segoe UI", "Microsoft YaHei", sans-serif; }
.app-shell { min-height: 100vh; }
.app-header {
  display: flex; align-items: center; gap: 24px;
  border-bottom: 1px solid #e4e7ed; background: #fff;
}
.app-title { font-weight: 600; }
.app-nav { display: flex; gap: 16px; }
.app-nav a { color: #606266; text-decoration: none; }
.app-nav a.router-link-active { color: #409eff; font-weight: 600; }
.app-token { margin-left: auto; font-size: 12px; color: #67c23a; }
.app-token.missing { color: #e6a23c; }
.login-card { margin-bottom: 16px; }
</style>