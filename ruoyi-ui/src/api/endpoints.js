/**
 * AGENT-DATA 契约路径常量（详设 §5.10.0）。
 *
 * 26 条 POST 路径集中在此文件：1 条 readiness + 25 个数据集接口。
 * 禁止在视图或其它模块里硬编码路径字符串。
 */
export const API_BASE = '/api/quant/agent/data/v1'

/** D0 就绪视图（26 个 dataset 的 dataStatus 矩阵） */
export const READINESS_PATH = `${API_BASE}/readiness`

/** D1–D25 数据接口：dataset 名 → 相对路径 */
export const DATASET_PATHS = Object.freeze({
  'market.bars': `${API_BASE}/market/bars`,
  'market.snapshot': `${API_BASE}/market/snapshot`,
  'market.calendar': `${API_BASE}/market/calendar`,
  'market.corporate-actions': `${API_BASE}/market/corporate-actions`,
  'market.context': `${API_BASE}/market/context`,
  'news.ticker': `${API_BASE}/news/ticker`,
  'news.announcements': `${API_BASE}/news/announcements`,
  'news.industry': `${API_BASE}/news/industry`,
  'news.market': `${API_BASE}/news/market`,
  'macro.series': `${API_BASE}/macro/series`,
  'macro.events': `${API_BASE}/macro/events`,
  'fundamentals.profile': `${API_BASE}/fundamentals/profile`,
  'fundamentals.statements': `${API_BASE}/fundamentals/statements`,
  'fundamentals.earnings-calendar': `${API_BASE}/fundamentals/earnings-calendar`,
  'sentiment.summary': `${API_BASE}/sentiment/summary`,
  'sentiment.posts': `${API_BASE}/sentiment/posts`,
  'capital.flows': `${API_BASE}/capital/flows`,
  'futures.supply-demand': `${API_BASE}/futures/supply-demand`,
  'global.positioning': `${API_BASE}/global/positioning`,
  'funds.data': `${API_BASE}/funds/data`,
  'knowledge.search': `${API_BASE}/knowledge/search`,
  'risk.events': `${API_BASE}/risk/events`,
  'industry.indicators': `${API_BASE}/industry/indicators`,
  'reference.dictionary': `${API_BASE}/reference/dictionary`,
  'reference.trading-constraints': `${API_BASE}/reference/trading-constraints`
})

/** 26 条 POST 路径（D0 + D1–D25），顺序与 §5.10 卡片一致 */
export const ALL_POST_PATHS = Object.freeze([READINESS_PATH, ...Object.values(DATASET_PATHS)])

/** 治理侧 DQ 分页（admin token，非 agent 契约） */
export const DQ_PAGE_PATH = '/api/quant/data/quality/page'