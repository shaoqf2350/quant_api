/**
 * AGENT-DATA 契约路径常量（详设 §5.10.0）。
 *
 * 26 条 POST 路径集中在此文件：1 条 readiness + 25 个数据集接口。
 * 禁止在视图或其它模块里硬编码路径字符串。
 *
 * 重要：这 26 条是**机器契约**（HMAC + IP 白名单），浏览器不得直接请求；
 * 页面只允许调用 ADMIN_READINESS_PATH（后台只读，Bearer token + 权限点）。
 */
export const API_BASE = '/api/quant/agent/data/v1'

/** D0 就绪视图（机器契约，仅 TA/服务器调用，浏览器禁用） */
export const READINESS_PATH = `${API_BASE}/readiness`

/** D1–D25 数据接口（机器契约，仅 TA/服务器调用，浏览器禁用） */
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

/** 26 条机器契约 POST 路径（D0 + D1–D25），仅供契约校验对照，浏览器不请求 */
export const ALL_POST_PATHS = Object.freeze([READINESS_PATH, ...Object.values(DATASET_PATHS)])

/**
 * 后台只读就绪视图（浏览器唯一入口）。
 * 与 D0 同形，但走 {code,data} 通用壳 + Bearer token + quant:data:readiness 权限。
 */
export const ADMIN_READINESS_PATH = '/api/quant/data/readiness'

/** 全表计数的二次取数来源（复用既有分页接口，不新增聚合接口） */
export const BAR_PAGE_PATH = "/api/quant/market/bar/page"
export const MESSAGE_PAGE_PATH = "/api/quant/research/message/page"

/** 治理侧 DQ 分页（admin token，非 agent 契约） */
export const DQ_PAGE_PATH = '/api/quant/data/quality/page'

/** 登录（取 admin token；与既有后台同一鉴权，不新造） */
export const LOGIN_PATH = '/auth/login'