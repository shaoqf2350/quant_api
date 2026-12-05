<template>
  <section class="page">
    <h2>数据审核 · 26 dataset × dataStatus</h2>
    <el-form :inline="true" class="filters">
      <el-form-item label="market">
        <el-input v-model="form.market" style="width: 120px" />
      </el-form-item>
      <el-form-item label="asOf">
        <el-input v-model="form.asOf" style="width: 220px" placeholder="2026-12-06T09:30:00Z" />
      </el-form-item>
      <el-form-item label="analysisDate">
        <el-input v-model="form.analysisDate" style="width: 140px" placeholder="2026-12-05" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="loading" @click="load">拉取真实接口</el-button>
      </el-form-item>
    </el-form>

    <el-alert v-if="error" :title="`接口未通：${error.code}`" :description="error.message"
              type="warning" :closable="false" show-icon class="alert" />

    <el-table :data="rows" v-loading="loading" empty-text="暂无数据（接口未通或尚未返回）" class="table"
              row-key="name" :expand-row-keys="expandedKeys" @expand-change="onExpand">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div class="detail">
            <p><strong>missingReason</strong>：{{ row.missingReason || '（空）' }}</p>
            <p><strong>coverage</strong>：{{ row.coverage?.from || '—' }} ~ {{ row.coverage?.to || '—' }}</p>
            <p><strong>count</strong>：{{ row.count }}</p>
            <p><strong>路径</strong>：{{ pathOf(row.name) }}</p>
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="name" label="dataset" min-width="220" />
      <el-table-column label="dataStatus" width="140">
        <template #default="{ row }">
          <StatusTag :status="row.status" />
        </template>
      </el-table-column>
      <el-table-column prop="count" label="count" width="100" />
      <el-table-column label="missingReason" min-width="320">
        <template #default="{ row }">
          <span :class="{ muted: !row.missingReason }">{{ row.missingReason || '（空）' }}</span>
        </template>
      </el-table-column>
    </el-table>

    <p class="summary" v-if="summary">
      dataStatus={{ summary.dataStatus }} · datasets={{ rows.length }} · ok={{ summary.ok }}
    </p>
  </section>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import StatusTag from '@/components/StatusTag.vue'
import { DATASET_PATHS, READINESS_PATH } from '@/api/endpoints'
import { postJson } from '@/api/http'

const form = reactive({
  market: 'a_share',
  asOf: new Date().toISOString().replace(/\.\d{3}Z$/, 'Z'),
  analysisDate: new Date().toISOString().slice(0, 10)
})
const rows = ref([])
const error = ref(null)
const summary = ref(null)
const loading = ref(false)
const expandedKeys = ref([])

function pathOf(name) {
  return DATASET_PATHS[name] || '（readiness）'
}

function onExpand(row, expanded) {
  expandedKeys.value = expanded ? [row.name] : []
}

onMounted(() => { load() })

async function load() {
  loading.value = true
  error.value = null
  const result = await postJson(READINESS_PATH, { ...form })
  loading.value = false
  if (!result.ok) {
    rows.value = []
    summary.value = null
    error.value = { code: result.code, message: result.message }
    return
  }
  const body = result.body || {}
  summary.value = { dataStatus: body.dataStatus, ok: body.ok }
  rows.value = (body.data?.datasets || []).map((item) => ({
    name: item.name,
    status: item.status,
    count: item.count,
    missingReason: item.missingReason,
    coverage: item.coverage
  }))
}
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
</style>