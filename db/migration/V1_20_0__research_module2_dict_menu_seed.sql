-- =====================================================================
-- QuantPF 模块二「研究与候选发现」：菜单与权限种子（V1_20_0，幂等）
-- 依据《详设_2_研究与候选发现详细设计方案_代码落地指导文档.md》§3.1
-- 结构：将既有「研究」菜单(1761400000000002200)升级为「量化研究」目录(M)，
--       原新闻研究链页面下移为子菜单(2300)，新增 8 个模块二页面(2301~2308)与按钮权限(2311~2328)。
-- 枚举字典说明：本系统枚举字典由后端 QuantDictEnum + /api/quant/dict/{enumName} 提供
--       （《详设_1_补充规范》§三），不重复落 sys_dict_data，避免双事实源。
-- =====================================================================

-- 1) 既有「研究」菜单升级为「量化研究」目录（M 型，component 置空）
UPDATE sys_menu
SET menu_name = '量化研究',
    menu_type = 'M',
    component = NULL,
    perms     = '',
    icon      = 'documentation',
    remark    = '模块二：研究与候选发现目录'
WHERE menu_id = 1761400000000002200;

-- 2) 原新闻研究链页面下移为子菜单（组件路径不变，路由变为 /quant/research/news-chain）
INSERT IGNORE INTO sys_menu VALUES (1761400000000002300, '新闻研究链', 1761400000000002200, 1, 'news-chain', 'quant/research/index', '', 'N', 'Y', 'C', '0', '0', 'quant:news:list', 'log', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '原新闻研究链页面（详设1 §10）');

-- 3) 原按钮权限改挂到新闻研究链子菜单下
UPDATE sys_menu SET parent_id = 1761400000000002300 WHERE menu_id IN (1761400000000002201, 1761400000000002202);

-- ---------------------------------------------------------------
-- 4) 模块二 8 个页面菜单（C 型）
-- ---------------------------------------------------------------
INSERT IGNORE INTO sys_menu VALUES (1761400000000002301, '每日速递', 1761400000000002200, 2, 'brief', 'quant/research/brief/index', '', 'N', 'Y', 'C', '0', '0', 'quant:research:brief:list', 'message', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '每日速递（决策J5）');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002302, '研究任务', 1761400000000002200, 3, 'task', 'quant/research/task/index', '', 'N', 'Y', 'C', '0', '0', 'quant:research:task:list', 'form', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '研究任务列表与新建向导');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002303, '智能体分析', 1761400000000002200, 4, 'agent', 'quant/research/agent/index', '', 'N', 'Y', 'C', '0', '0', 'quant:research:agent:list', 'skill', '', '', NULL, NULL, SYSDATE(), NULL, NULL, 'TradingAgents 多智能体分析任务入口');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002304, '事实与证据', 1761400000000002200, 5, 'claim', 'quant/research/claim/index', '', 'N', 'Y', 'C', '0', '0', 'quant:research:claim:list', 'validCode', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '事实主张核验与证据链');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002305, '候选池', 1761400000000002200, 6, 'candidate', 'quant/research/candidate/index', '', 'N', 'Y', 'C', '0', '0', 'quant:research:candidate:list', 'star', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '筛选运行与候选评估');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002306, '研究卡', 1761400000000002200, 7, 'card', 'quant/research/card/index', '', 'N', 'Y', 'C', '0', '0', 'quant:research:card:list', 'edit', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '研究决策卡与审核');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002307, '研究问答', 1761400000000002200, 8, 'qa', 'quant/research/qa/index', '', 'N', 'Y', 'C', '0', '0', 'quant:research:qa:view', 'question', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '自然语言研究问答（SSE）');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002308, '交接记录', 1761400000000002200, 9, 'handoff', 'quant/research/handoff/index', '', 'N', 'Y', 'C', '0', '0', 'quant:research:handoff:list', 'tree-table', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '候选交接模块三记录');

-- ---------------------------------------------------------------
-- 5) 按钮权限（F 型）
-- ---------------------------------------------------------------
-- 每日速递
INSERT IGNORE INTO sys_menu VALUES (1761400000000002311, '速递查看', 1761400000000002301, 1, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:brief:view', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002312, '速递发布撤回', 1761400000000002301, 2, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:brief:publish', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
-- 研究任务
INSERT IGNORE INTO sys_menu VALUES (1761400000000002313, '任务创建', 1761400000000002302, 1, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:task:create', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002314, '任务重试', 1761400000000002302, 2, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:task:retry', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002315, '任务取消', 1761400000000002302, 3, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:task:cancel', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
-- 智能体分析
INSERT IGNORE INTO sys_menu VALUES (1761400000000002316, '智能体查看', 1761400000000002303, 1, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:agent:view', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002317, '智能体发起', 1761400000000002303, 2, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:agent:create', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002318, '智能体取消', 1761400000000002303, 3, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:agent:cancel', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
-- 事实与证据
INSERT IGNORE INTO sys_menu VALUES (1761400000000002319, '事实核验', 1761400000000002304, 1, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:claim:verify', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
-- 候选池
INSERT IGNORE INTO sys_menu VALUES (1761400000000002320, '候选查看', 1761400000000002305, 1, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:candidate:view', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
-- 研究卡
INSERT IGNORE INTO sys_menu VALUES (1761400000000002321, '研究卡查看', 1761400000000002306, 1, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:card:view', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002322, '研究卡确认', 1761400000000002306, 2, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:card:confirm', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002323, '研究卡否决', 1761400000000002306, 3, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:card:reject', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002324, '研究卡暂缓', 1761400000000002306, 4, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:card:defer', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
INSERT IGNORE INTO sys_menu VALUES (1761400000000002325, '研究卡覆盖', 1761400000000002306, 5, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:card:override', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
-- 研究问答
INSERT IGNORE INTO sys_menu VALUES (1761400000000002326, '问答提问', 1761400000000002307, 1, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:qa:ask', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');
-- 交接记录
INSERT IGNORE INTO sys_menu VALUES (1761400000000002327, '交接查看', 1761400000000002308, 1, '', '', '', 'N', 'Y', 'F', '0', '0', 'quant:research:handoff:view', '#', '', '', NULL, NULL, SYSDATE(), NULL, NULL, '');

-- ---------------------------------------------------------------
-- 6) 超级管理员角色自动可见（sys_role_menu：角色 1761300000000000001 为超级管理员，
--    RuoYi 超管默认拥有全部菜单，无需逐条挂接；如存在非超管的业务审核角色，由运营界面配置）
-- ---------------------------------------------------------------
