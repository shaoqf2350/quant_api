-- =====================================================================
-- QuantPF Step 1（任务 T1）：一期菜单按业务主线重分组、重命名与非一期页面隐藏
-- 依据：《QuantPF一期菜单重构与核心能力补齐详细设计方案.md》REQ-01 / REQ-02
-- 原则：
--   1) 纯 sys_menu 调整，不改任何前端 component / path / 后端 perms；
--   2) 按 component + status='0' 精准匹配，兼容历史 V1_20_1 / V1_35_0 种子顺序；
--   3) 6 个非一期页面仅设 visible='1'（保留 status='0' 与权限，支持直链排障与随时恢复）；
--   4) 幂等可重复执行；配套回滚脚本：doc/sql/rollback_V1_54_0_menu_reorg.sql。
-- =====================================================================

START TRANSACTION;

-- ---------------------------------------------------------------------
-- 1) 一级业务目录调整（按 1→2→3 业务主线排序：基础配置 → 价值数据中心 → AI 智能投研）
-- ---------------------------------------------------------------------

-- 1.1 新增一级目录：基础配置（menu_id = 1761400000000002900）
INSERT INTO sys_menu (
    menu_id, menu_name, parent_id, order_num, path, component, query_param,
    is_frame, is_cache, menu_type, visible, status, perms, icon,
    create_dept, create_by, create_time, update_by, update_time, remark
)
VALUES (
    1761400000000002900, '基础配置', 0, 10, 'quant-base', NULL, '',
    'N', 'Y', 'M', '0', '0', '', 'build',
    NULL, NULL, UTC_TIMESTAMP(), NULL, UTC_TIMESTAMP(), '一期基础信息配置目录（交易日历、标的台账、市场能力、行业概念）'
)
ON DUPLICATE KEY UPDATE
    menu_name   = VALUES(menu_name),
    parent_id   = 0,
    order_num   = 10,
    path        = 'quant-base',
    component   = NULL,
    menu_type   = 'M',
    visible     = '0',
    status      = '0',
    icon        = 'build',
    remark      = VALUES(remark),
    update_time = UTC_TIMESTAMP();

-- 1.2 既有「量化数据」(2000) 重命名为「价值数据中心」（保留 menu_id 与 path='quant'）
UPDATE sys_menu
SET menu_name   = '价值数据中心',
    parent_id   = 0,
    order_num   = 11,
    visible     = '0',
    status      = '0',
    remark      = '一期价值数据目录（盘口K线、新闻资讯、公司行为、数据源与采集监控）',
    update_time = UTC_TIMESTAMP()
WHERE menu_id = 1761400000000002000
  AND menu_type = 'M';

-- 1.3 既有「量化研究」(2200) 提升为一级目录并重命名为「AI 智能投研」
UPDATE sys_menu
SET menu_name   = 'AI 智能投研',
    parent_id   = 0,
    order_num   = 12,
    path        = 'quant-ai',
    component   = NULL,
    menu_type   = 'M',
    visible     = '0',
    status      = '0',
    icon        = 'skill',
    remark      = '一期 AI 智能投研目录（智能投研任务、量化初筛候选池、AI 投研问答）',
    update_time = UTC_TIMESTAMP()
WHERE menu_id = 1761400000000002200
  AND menu_type = 'M';

-- 1.4 角色授权补齐：凡已拥有原「量化数据」(2000) 或其下任一基础配置子页的非超管角色，自动补授「基础配置」(2900) 目录权限
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT DISTINCT rm.role_id, 1761400000000002900
FROM sys_role_menu rm
LEFT JOIN sys_role_menu existing
       ON existing.role_id = rm.role_id
      AND existing.menu_id = 1761400000000002900
WHERE rm.menu_id IN (
          1761400000000002000,
          1761400000000002100,
          1761400000000002101
      )
  AND existing.menu_id IS NULL;

-- 1.5 角色授权补齐：原「新闻与公告资讯」和「人工消息中心」移至「价值数据中心」(2000) 下，
--     凡拥有这两页的非超管角色若尚未拥有「价值数据中心」(2000) 目录权限，则自动补授（防菜单孤儿不可见）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT DISTINCT rm.role_id, 1761400000000002000
FROM sys_role_menu rm
JOIN sys_menu m ON m.menu_id = rm.menu_id
LEFT JOIN sys_role_menu existing
       ON existing.role_id = rm.role_id
      AND existing.menu_id = 1761400000000002000
WHERE m.menu_type = 'C'
  AND m.status = '0'
  AND m.component IN ('quant/research/index', 'quant/research/message/index')
  AND existing.menu_id IS NULL;

-- ---------------------------------------------------------------------
-- 2) 二级菜单重挂、重命名与排序（仅匹配 status='0' 的有效页面，不碰已停用历史行）
-- ---------------------------------------------------------------------

-- 2.1 「基础配置」(2900) 下菜单
UPDATE sys_menu
SET parent_id   = 1761400000000002900,
    menu_name   = '市场与交易日历',
    order_num   = 1,
    visible     = '0',
    remark      = '维护各市场交易日历、开休市日期与交易时段',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/calendar/index'
  AND menu_type = 'C'
  AND status = '0';

UPDATE sys_menu
SET parent_id   = 1761400000000002900,
    menu_name   = '标的基础台账',
    order_num   = 2,
    visible     = '0',
    remark      = '维护股票/期货/指数基础信息、状态与可交易性',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/instrument/index'
  AND menu_type = 'C'
  AND status = '0';

-- 2.2 「价值数据中心」(2000) 下菜单
UPDATE sys_menu
SET parent_id   = 1761400000000002000,
    menu_name   = '盘口与K线数据',
    order_num   = 1,
    visible     = '0',
    remark      = '每日K线、市场状态、容量评估与量价特征',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/market/index'
  AND menu_type = 'C'
  AND status = '0';

UPDATE sys_menu
SET parent_id   = 1761400000000002000,
    menu_name   = '新闻与公告资讯',
    order_num   = 2,
    visible     = '0',
    remark      = '外部采集新闻与公告原文查询及来源追溯',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/index'
  AND menu_type = 'C'
  AND status = '0';

UPDATE sys_menu
SET parent_id   = 1761400000000002000,
    menu_name   = '人工消息中心',
    order_num   = 3,
    visible     = '0',
    remark      = '人工录入、修订、发布与撤回重要消息',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/message/index'
  AND menu_type = 'C'
  AND status = '0';

UPDATE sys_menu
SET parent_id   = 1761400000000002000,
    menu_name   = '公司行为与合约事件',
    order_num   = 4,
    visible     = '0',
    remark      = '股票分红送转除权与期货合约交割换月事件',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/event/index'
  AND menu_type = 'C'
  AND status = '0';

UPDATE sys_menu
SET parent_id   = 1761400000000002000,
    menu_name   = '数据源管理',
    order_num   = 5,
    visible     = '0',
    remark      = '外部数据源与来源组配置及连通性校验',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/data-source/index'
  AND menu_type = 'C'
  AND status = '0';

UPDATE sys_menu
SET parent_id   = 1761400000000002000,
    menu_name   = '采集与质量监控',
    order_num   = 6,
    visible     = '0',
    remark      = '数据质量问题、原始快照、采集任务与点时版本监控',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/data-quality/index'
  AND menu_type = 'C'
  AND status = '0';

-- 2.3 「AI 智能投研」(2200) 下菜单
UPDATE sys_menu
SET parent_id   = 1761400000000002200,
    menu_name   = '智能投研任务',
    order_num   = 1,
    visible     = '0',
    remark      = '一期核心主线：选标的/初筛 → 准备快照 → 推送 TradingAgents → 查看回填报告',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/seminar/index'
  AND menu_type = 'C'
  AND status = '0';

UPDATE sys_menu
SET parent_id   = 1761400000000002200,
    menu_name   = '量化初筛候选池',
    order_num   = 2,
    visible     = '0',
    remark      = '量化筛选运行与候选标的评估（承接安全边际初筛）',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/candidate/index'
  AND menu_type = 'C'
  AND status = '0';

UPDATE sys_menu
SET parent_id   = 1761400000000002200,
    menu_name   = 'AI 投研问答',
    order_num   = 3,
    visible     = '0',
    remark      = '基于研究库与报告的自然语言流式问答',
    update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/qa/index'
  AND menu_type = 'C'
  AND status = '0';

-- ---------------------------------------------------------------------
-- 3) 隐藏 6 个非一期页面（仅设 visible='1'，保持 status='0' 与权限不变）
--    包括：每日速递、研究任务、智能体分析、事实与证据、研究卡、交接记录
-- ---------------------------------------------------------------------
UPDATE sys_menu
SET visible     = '1',
    update_time = UTC_TIMESTAMP()
WHERE menu_type = 'C'
  AND status = '0'
  AND component IN (
      'quant/research/brief/index',
      'quant/research/task/index',
      'quant/research/agent/index',
      'quant/research/claim/index',
      'quant/research/card/index',
      'quant/research/handoff/index'
  );

COMMIT;
