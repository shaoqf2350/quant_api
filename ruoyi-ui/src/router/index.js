import { createRouter, createWebHashHistory } from 'vue-router'
import DataAudit from '@/views/DataAudit.vue'
import DataMonitor from '@/views/DataMonitor.vue'

const routes = [
  { path: '/', redirect: '/agent/data-audit' },
  { path: '/agent/data-audit', name: 'data-audit', component: DataAudit, meta: { title: '数据审核' } },
  { path: '/agent/data-monitor', name: 'data-monitor', component: DataMonitor, meta: { title: '数据监控' } }
]

export default createRouter({ history: createWebHashHistory(), routes })