-- =============================================================================
-- V1_57_0 数据接入相关功能菜单（复权行情 / 加权行情 / 过渡期数据管理）
--
-- 用户明确要求（2026-12-13）：
--   「要有对应的功能菜单便于用户查看(包括这些数据也是，要有功能菜单，供用户查看和维护)」
--
-- 本脚本在既有「价值数据中心(1761400000000002000)」下新增三个页面菜单 +
-- 相应按钮权限，并授权给 superadmin 角色：
--   1) 复权行情   quant/adjusted/index   perms=quant:adjusted:list
--        查看/维护 quantpf_market_bar_adjusted（qfq/hfq），支持按标的/周期/口径/来源筛选，
--        可手动触发复权采集与删除无效行。
--   2) 加权行情   quant/weighted/index   perms=quant:weighted:list
--        查看/维护 8888 加权序列（source=DERIVED_WEIGHTED），显示合成算法版本、
--        成分合约数、与主连的价差，可手动触发重算。
--   3) 过渡期数据 quant/transitional/index perms=quant:transitional:list
--        查看 authorization_status=PENDING 的原始快照与对应行情覆盖，
--        显示「是否已对 TA 放行」及放行开关状态，提醒生产前必须关闭。
--
-- 幂等：全部用 INSERT ... WHERE NOT EXISTS（按 path + parent_id 判重），可重复执行。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN (...); DELETE FROM sys_menu WHERE menu_id IN (...);
-- =============================================================================

-- ---------- 1. 复权行情 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002941, '复权行情', 1761400000000002000, 7, 'adjusted', 'quant/adjusted/index', 1, 0,
       'C', '0', '0', 'quant:adjusted:list', 'chart', 1761000000000000100, 1, NOW(),
       '复权行情(qfq/hfq)浏览与维护：独立于不复权主表，口径与来源进唯一键'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002941);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002942, '复权采集', 1761400000000002941, 1, '', '', 1, 0,
       'F', '0', '0', 'quant:adjusted:collect', '#', 1761000000000000100, 1, NOW(),
       '对指定标的触发腾讯前复权/后复权采集'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002942);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002943, '复权删除', 1761400000000002941, 2, '', '', 1, 0,
       'F', '0', '0', 'quant:adjusted:remove', '#', 1761000000000000100, 1, NOW(),
       '删除错误或过期的复权行（仅限本表，不影响不复权主表）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002943);

-- ---------- 2. 加权行情 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002951, '加权行情', 1761400000000002000, 8, 'weighted', 'quant/weighted/index', 1, 0,
       'C', '0', '0', 'quant:weighted:list', 'chart', 1761000000000000100, 1, NOW(),
       '加权(8888)序列浏览与维护：由交易所全合约按持仓量合成，记录算法版本与成分数'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002951);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002952, '加权重算', 1761400000000002951, 1, '', '', 1, 0,
       'F', '0', '0', 'quant:weighted:rebuild', '#', 1761000000000000100, 1, NOW(),
       '按当前算法重算指定品种的加权序列（覆盖 source=DERIVED_WEIGHTED 行）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002952);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002953, '加权校验', 1761400000000002951, 2, '', '', 1, 0,
       'F', '0', '0', 'quant:weighted:verify', '#', 1761000000000000100, 1, NOW(),
       '用第二数据源(东财datacenter)独立复算同一日加权价并与库内值比对'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002953);

-- ---------- 3. 过渡期数据管理 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002961, '过渡期数据', 1761400000000002000, 9, 'transitional', 'quant/transitional/index', 1, 0,
       'C', '0', '0', 'quant:transitional:list', 'lock', 1761000000000000100, 1, NOW(),
       '过渡期免费源数据总览：授权状态PENDING、覆盖区间、是否已对TA放行'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002961);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002962, '放行状态查询', 1761400000000002961, 1, '', '', 1, 0,
       'F', '0', '0', 'quant:transitional:release:view', '#', 1761000000000000100, 1, NOW(),
       '查看当前过渡期放行开关与白名单（只读，开关只能改配置不能改库）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002962);

-- ---------- 授权给 superadmin ----------
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1761300000000000001, m.menu_id FROM sys_menu m
WHERE m.menu_id IN (1761400000000002941, 1761400000000002942, 1761400000000002943,
                    1761400000000002951, 1761400000000002952, 1761400000000002953,
                    1761400000000002961, 1761400000000002962)
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm
                  WHERE rm.role_id = 1761300000000000001 AND rm.menu_id = m.menu_id);
