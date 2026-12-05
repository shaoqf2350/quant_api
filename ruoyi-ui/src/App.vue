<template>
  <el-container class="app-shell">
    <el-header class="app-header">
      <span class="app-title">QuantPF 数据审计 / 监控</span>
      <nav class="app-nav">
        <router-link to="/agent/data-audit">数据审核</router-link>
        <router-link to="/agent/data-monitor">数据监控</router-link>
      </nav>
      <span class="app-token" :class="{ missing: !hasToken }">
        {{ hasToken ? 'token 已注入' : 'token 缺失（localStorage 无 Admin-Token）' }}
      </span>
    </el-header>
    <el-main>
      <router-view />
    </el-main>
  </el-container>
</template>

<script setup>
import { currentToken } from '@/api/http'

const hasToken = Boolean(currentToken())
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
</style>