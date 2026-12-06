<template>
  <section class="page">
    <h2>数据审核 · 26 dataset × dataStatus</h2>
    <el-form :inline="true" class="filters">
      <el-form-item label="market">
        <el-input v-model="form.market" style="width: 120px" />
      </el-form-item>
      <el-form-item label="asOf">
        <el-input v-model="form.asOf" style="width: 220px" placeholder="2026-12-05T00:00:00Z" />
      </el-form-item>
      <el-form-item label="analysisDate">
        <el-input v-model="form.analysisDate" style="width: 140px" placeholder="2026-12-05" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="loading" @click="load">刷新</el-button>
      </el-form-item>
    </el-form>

    <el-alert v-if="error" :title="`接口未通：${error.code}`" :description="error.message"
              type="warning" :closable="false" show-icon class="alert" />

    <p class="summary" v-if="summary">
      dataStatus={{ summary.dataStatus }} · datasets={{ rows.length }} · READY={{ summary.ready }}
      · PARTIAL={{ summary.partial }} · NOT_READY={{ summary.notReady }}
      <span v-if="showEvidence" class="evidence">EVIDENCE-UI-AUDIT STATUS={{ summary.status }} DATASETS={{ rows.length }} READY={{ summary.ready }} PARTIAL={{ summary.partial }} NOT_READY={{ summary.notReady }}</span>
    </p>
    <el-table :data="rows" v-loading="loading" empty-text="暂无数据（接口未通或尚未返回）" class="table"
              row-key="name" :expand-row-keys="expandedKeys" @expand-change="onExpand">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div class="detail">
            <p><strong>missingReason</strong>：{{ row.missingReason || '（空）' }}</p>
            <p><strong>coverage</strong>：{{ row.coverage?.from || '—' }} ~ {{ row.coverage?.to || '—' }}</p>
            <p><strong>count</strong>：{{ row.count }}</p>
            <p><strong>机器契约路径（仅 TA 可调）</strong>：{{ pathOf(row.name) }}</p>
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="name" label="dataset" min-width="220" />
      <el-table-column label="dataStatus" width="140">
        <template #default="{ row }">
          <StatusTag :status="row.status" />
        </template>
      </el-table-column>
      <el-table-column label="count（窗口/全表）" width="150">
        <template #default="{ row }">
          <span>{{ countText(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="missingReason" min-width="320">
        <template #default="{ row }">
          <span :class="{ muted: !row.missingReason }">{{ row.missingReason || '（空）' }}</span>
        </template>
      </el-table-column>
    </el-table>


  </section>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import StatusTag from '@/components/StatusTag.vue'
import { ADMIN_READINESS_PATH, BAR_PAGE_PATH, DATASET_PATHS, MESSAGE_PAGE_PATH } from '@/api/endpoints'
import { getJson, currentToken } from '@/api/http'

const form = reactive({
  market: 'a_share',
  asOf: new Date().toISOString().replace(/\.\d{3}Z$/, 'Z'),
  analysisDate: new Date().toISOString().slice(0, 10)
})
const rows = ref([])
const error = ref(null)
const summary = ref(null)
const loading = ref(false)
const showEvidence = import.meta.env.VITE_SHOW_EVIDENCE === "true"
const totals = reactive({ bars: null, messages: null })
const expandedKeys = ref([])

function pathOf(name) {
  return DATASET_PATHS[name] || '（readiness）'
}

/**
 * 双值计数：窗口值来自 readiness（count），全表值用既有分页接口二次取数。
 * 不新增后端聚合接口；取不到时只显示窗口值，不编造。
 */
function countText(row) {
  if (row.name === 'market.bars') {
    return totals.bars == null ? String(row.count) : `${row.count} / ${totals.bars}`
  }
  if (row.name.startsWith('news.')) {
    return totals.messages == null ? String(row.count) : `${row.count} / ${totals.messages}`
  }
  if (row.name === 'market.calendar') {
    return `${row.count} / ${row.count}`
  }
  return String(row.count)
}

async function loadTotals() {
  const [bars, messages] = await Promise.all([
    getJson(BAR_PAGE_PATH, { pageNum: 1, pageSize: 1 }),
    getJson(MESSAGE_PAGE_PATH, { pageNum: 1, pageSize: 1, management: true })
  ])
  totals.bars = bars.ok ? (bars.body?.data?.total ?? null) : null
  totals.messages = messages.ok ? (messages.body?.data?.total ?? null) : null
}

function onExpand(row, expanded) {
  expandedKeys.value = expanded ? [row.name] : []
}

async function load() {
  loading.value = true
  error.value = null
  if (!currentToken()) {
    loading.value = false
    error.value = { code: '401', message: '缺少 Admin-Token：请先在顶栏登录或用 token 注入' }
    rows.value = []
    summary.value = null
    return
  }
  const result = await getJson(ADMIN_READINESS_PATH, { ...form })
  loading.value = false
  if (!result.ok) {
    rows.value = []
    summary.value = null
    error.value = { code: result.code, message: result.message }
    return
  }
  const d0 = result.body?.data || {}
  const list = (d0.data?.datasets || []).map((item) => ({
    name: item.name,
    status: item.status,
    count: item.count,
    missingReason: item.missingReason,
    coverage: item.coverage
  }))
  rows.value = list
  loadTotals()
  const acc = { READY: 0, PARTIAL: 0, NOT_READY: 0 }
  list.forEach((item) => {
    if (acc[item.status] !== undefined) {
      acc[item.status] += 1
    }
  })
  summary.value = {
    dataStatus: d0.dataStatus,
    ready: acc.READY,
    partial: acc.PARTIAL,
    notReady: acc.NOT_READY,
    status: list.length > 0 ? 'DATA' : 'EMPTY'
  }
}

onMounted(() => {
  load()
})
</script>

<style scoped>
.page { padding: 8px 4px; }
.filters { margin-bottom: 8px; }
.alert { margin-bottom: 12px; }
.table { width: 100%; }
.detail { padding: 8px 24px; color: #606266; }
.detail p { margin: 4px 0; }
.muted { color: #a8abb2; }
.summary { color: #909399; font-size: 12px; }
.evidence { margin-left: 12px; color: #67c23a; font-weight: 600; }
</style>