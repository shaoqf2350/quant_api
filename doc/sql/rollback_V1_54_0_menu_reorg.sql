-- =====================================================================
-- 回滚脚本：撤销 V1_54_0__menu_reorg_phase1.sql 的菜单重分组、重命名与隐藏
-- 说明：仅恢复 sys_menu 的目录层级、名称、排序与 visible，不删除任何业务数据。
-- =====================================================================

START TRANSACTION;

-- 1) 恢复「量化数据」(2000) 与「量化研究」(2200) 原结构
UPDATE sys_menu
SET menu_name   = '量化数据',
    parent_id   = 0,
    order_num   = 10,
    visible     = '0',
    remark      = '量化交易数据治理目录',
    update_time = UTC_TIMESTAMP()
WHERE menu_id = 1761400000000002000
  AND menu_type = 'M';

UPDATE sys_menu
SET menu_name   = '量化研究',
    parent_id   = 1761400000000002000,
    order_num   = 5,
    path        = 'research',
    icon        = 'documentation',
    visible     = '0',
    remark      = '模块二：研究与候选发现目录',
    update_time = UTC_TIMESTAMP()
WHERE menu_id = 1761400000000002200
  AND menu_type = 'M';

-- 2) 恢复原「量化数据」(2000) 下二级菜单
UPDATE sys_menu SET parent_id = 1761400000000002000, menu_name = '数据源管理', order_num = 1, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/data-source/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002000, menu_name = '数据质量', order_num = 2, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/data-quality/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002000, menu_name = '标的', order_num = 3, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/instrument/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002000, menu_name = '交易日历', order_num = 4, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/calendar/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002000, menu_name = '事件', order_num = 6, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/event/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002000, menu_name = '市场', order_num = 7, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/market/index' AND menu_type = 'C' AND status = '0';

-- 3) 恢复原「量化研究」(2200) 下二级菜单及 6 个页面的可见性
UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '新闻与材料查询', order_num = 1, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '每日速递', order_num = 2, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/brief/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '研究任务', order_num = 3, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/task/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '智能体分析', order_num = 4, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/agent/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '事实与证据', order_num = 5, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/claim/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '候选池', order_num = 6, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/candidate/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '研究卡', order_num = 7, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/card/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '研究问答', order_num = 8, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/qa/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '交接记录', order_num = 9, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/handoff/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '消息中心', order_num = 10, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/message/index' AND menu_type = 'C' AND status = '0';

UPDATE sys_menu SET parent_id = 1761400000000002200, menu_name = '智能投研室', order_num = 21, visible = '0', update_time = UTC_TIMESTAMP()
WHERE component = 'quant/research/seminar/index' AND menu_type = 'C' AND status = '0';

-- 4) 移除新增的「基础配置」(2900) 目录及关联授权
DELETE FROM sys_role_menu WHERE menu_id = 1761400000000002900;
DELETE FROM sys_menu WHERE menu_id = 1761400000000002900;

COMMIT;
