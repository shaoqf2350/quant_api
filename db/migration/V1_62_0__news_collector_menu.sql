-- =============================================================================
-- V1_62_0  临时多源采集模块（阶段1）菜单与按钮权限
--
-- 位置：基础配置(1761400000000002900) 下新增「采集管理」页面，仅 superadmin 授权。
-- 权限：页面/查看 quant:collector:view；维护（自选池）quant:collector:edit。
-- 幂等：按 menu_id 判重；可重复执行。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN (1761400000000030100,1761400000000030101);
--       DELETE FROM sys_menu WHERE menu_id IN (1761400000000030100,1761400000000030101);
-- =============================================================================

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
    menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000030100, '采集管理', 1761400000000002900, 5, 'collector', 'quant/collector/index', 1, 0,
    'C', '0', '0', 'quant:collector:view', 'operation', 1761000000000000100, 1, NOW(),
    '临时多源采集管理：源与健康状态、A股自选池、告警历史、运行日志（引擎默认关闭；阶段1框架）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000030100);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
    menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000030101, '维护采集', 1761400000000030100, 1, '', '', 1, 0,
    'F', '0', '0', 'quant:collector:edit', '#', 1761000000000000100, 1, NOW(),
    '增删 A 股自选池；源/路由配置在阶段2接入源时管理'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000030101);

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1761300000000000001, m.menu_id FROM sys_menu m
WHERE m.menu_id IN (1761400000000030100, 1761400000000030101)
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm
                  WHERE rm.role_id = 1761300000000000001 AND rm.menu_id = m.menu_id);
