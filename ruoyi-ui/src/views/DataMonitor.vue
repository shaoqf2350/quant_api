<template>
  <section class="page">
    <h2>数据监控 · readiness 汇总 + DQ 列表</h2>

    <el-card shadow="never" class="card">
      <template #header>readiness 汇总</template>
      <el-alert v-if="readinessError" :title="`readiness 接口未通：${readinessError.code}`"
                :description="readinessError.message" type="warning" :closable="false" show-icon />
      <div v-if="counts.total > 0" class="counts">
        <span v-for="item in countList" :key="item.status" class="count-item">
          <StatusTag :status="item.status" /> <strong>{{ item.value }}</strong>
        </span>
        <span class="count-item">DATA_STATUS=<strong>{{ dataStatus }}</strong></span>
      </div>
      <el-empty v-else description="暂无 readiness 数据（接口未通或尚未返回）" :image-size="60" />
      <el-table :data="metaRows" size="small" class="meta-table" :show-header="false">
        <el-table-column prop="label" label="项" width="160" />
        <el-table-column prop="value" label="值" />
      </el-table>
    </el-card>

    <el-card shadow="never" class="card">
      <template #header>
        DQ 列表（OPEN 优先）
        <span class="dq-open">dq_open = {{ dqOpen }}</span>
        <span v-if="synthRows > 0" class="synth-count">SYNTH_ROWS = {{ synthRows }}</span>
      </template>
      <el-alert v-if="dqError" :title="`DQ 接口未通：${dqError.code}`" :description="dqError.message"
                type="warning" :closable="false" show-icon />
      <el-table :data="dqRows" v-loading="loading" empty-text="暂无 DQ 记录" class="table"
                :row-class-name="rowClass">
        <el-table-column prop="issueCode" label="issue_code" min-width="240" />
        <el-table-column prop="dimension" label="dimension" width="150" />
        <el-table-column prop="issueStatus" label="issue_status" width="120" />
        <el-table-column prop="qualityStatus" label="quality_status" width="150" />
        <el-table-column prop="severity" label="severity" width="100" />
        <el-table-column prop="actionTaken" label="action_taken" min-width="260" />
      </el-table>
      <p class="hint">
        高亮规则：issue_code 含 <code>SYNTH</code> 的行标为合成占位（对应
        <code>pit_version LIKE 'SYNTH-%'</code> 的换手率占位数据，待会员开通后用 daily_basic 换真）。
      </p>
      <p class="summary" v-if="summary">
        <span v-if="showEvidence" class="evidence">EVIDENCE-UI-MONITOR STATUS={{ summary.status }} DQ_OPEN={{ dqOpen }} SYNTH_ROWS={{ synthRows }} CALENDAR_COUNT={{ calendarCount }}</span>
      </p>
    </el-card>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import StatusTag from '@/components/StatusTag.vue'
import { ADMIN_READINESS_PATH, DQ_PAGE_PATH } from '@/api/endpoints'
import { getJson, currentToken } from '@/api/http'

const counts = ref({ READY: 0, PARTIAL: 0, NOT_READY: 0, total: 0 })
const dataStatus = ref('—')
const readinessError = ref(null)
const dqRows = ref([])
const dqError = ref(null)
const dqOpen = ref(0)
const synthRows = ref(0)
const loading = ref(false)
const summary = ref(null)
const lastCollectedAt = ref("—")
const membership = ref("—")
const calendarCount = ref(0)
const showEvidence = import.meta.env.VITE_SHOW_EVIDENCE === "true"

const metaRows = computed(() => [
  { label: "最近采集时间（max coverage.to）", value: lastCollectedAt.value },
  { label: "会员状态", value: membership.value }
])


const countList = computed(() => [
  { status: 'READY', value: counts.value.READY },
  { status: 'PARTIAL', value: counts.value.PARTIAL },
  { status: 'NOT_READY', value: counts.value.NOT_READY }
])

function rowClass({ row }) {
  return row?.issueCode?.includes('SYNTH') ? 'synth-row' : ''
}

async function loadReadiness() {
  const result = await getJson(ADMIN_READINESS_PATH, {
    market: 'a_share',
    asOf: new Date().toISOString().replace(/\.\d{3}Z$/, 'Z'),
    analysisDate: new Date().toISOString().slice(0, 10)
  })
  if (!result.ok) {
    readinessError.value = { code: result.code, message: result.message }
    return
  }
  readinessError.value = null
  const d0 = result.body?.data || {}
  dataStatus.value = d0.dataStatus || '—'
  const list = d0.data?.datasets || []
  const acc = { READY: 0, PARTIAL: 0, NOT_READY: 0 }
  list.forEach((item) => {
    if (acc[item.status] !== undefined) {
      acc[item.status] += 1
    }
  })
  counts.value = { ...acc, total: list.length }
  membership.value = d0.source?.membership || '—'
  // readiness 未暴露“采集时间戳”，用已有数据集的 coverage.to 近似；
  // 日历/字典属全量快照（覆盖全年或长期有效），会污染“最近采集”，故排除。
  const times = list
    .filter((item) => !item.name.startsWith('reference.') && item.name !== 'market.calendar')
    .map((item) => item.coverage?.to)
    .filter(Boolean)
    .sort()
  lastCollectedAt.value = times.length > 0 ? times[times.length - 1] : '—'
  calendarCount.value = list.find((item) => item.name === 'market.calendar')?.count ?? 0
}

async function loadDq() {
  loading.value = true
  const result = await getJson(DQ_PAGE_PATH, { issueStatus: 'OPEN', pageNum: 1, pageSize: 100 })
  loading.value = false
  if (!result.ok) {
    dqError.value = { code: result.code, message: result.message }
    dqRows.value = []
    dqOpen.value = 0
    synthRows.value = 0
    return
  }
  dqError.value = null
  const page = result.body?.data || {}
  dqRows.value = page.rows || []
  dqOpen.value = typeof page.total === 'number' ? page.total : dqRows.value.length
  synthRows.value = dqRows.value.filter((row) => row.issueCode?.includes('SYNTH')).length
}

onMounted(async () => {
  if (!currentToken()) {
    readinessError.value = { code: '401', message: '缺少 Admin-Token：请先在顶栏登录或用 token 注入' }
    dqError.value = { code: '401', message: '缺少 Admin-Token：请先在顶栏登录或用 token 注入' }
    return
  }
  await loadReadiness()
  await loadDq()
  summary.value = {
    status: dqOpen.value > 0 || counts.value.total > 0 ? 'DATA' : 'EMPTY'
  }
})
</script>

<style scoped>
.page { padding: 8px 4px; }
.card { margin-bottom: 16px; }
.counts { display: flex; gap: 20px; align-items: center; }
.count-item { font-size: 13px; color: #606266; }
.dq-open { margin-left: 12px; font-size: 12px; color: #e6a23c; }
.synth-count { margin-left: 12px; font-size: 12px; color: #e6a23c; font-weight: 600; }
.table { width: 100%; }
:deep(.synth-row) { background: rgba(230, 162, 60, 0.18) !important; }
.hint { font-size: 12px; color: #909399; }
.summary { margin: 8px 0 0; }
.evidence { color: #67c23a; font-weight: 600; font-size: 12px; }
.meta-table { margin-top: 8px; }
</style>