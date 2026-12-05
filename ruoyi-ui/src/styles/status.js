/**
 * 三态固定样式：READY 绿 / PARTIAL 琥珀 / NOT_READY 灰。
 * 明确不使用红色——红色在本系统保留给"故障"，避免与"未就绪"混淆。
 */
export const STATUS_META = Object.freeze({
  READY: { label: 'READY', color: '#67C23A', background: 'rgba(103,194,58,0.12)' },
  PARTIAL: { label: 'PARTIAL', color: '#E6A23C', background: 'rgba(230,162,60,0.14)' },
  NOT_READY: { label: 'NOT_READY', color: '#909399', background: 'rgba(144,147,153,0.14)' }
})

export function metaOf(status) {
  return STATUS_META[status] || STATUS_META.NOT_READY
}