-- =====================================================================
-- 「集成配置」目录菜单（幂等）
--   目标结构：系统管理(1761400000000000001) → 集成配置(M) → Dify 应用(C)
--   背景：设计文档写三级菜单，初版 SQL 直接把 Dify 应用挂在系统管理下（二级）。
--   执行顺序：本文件 → 2026-12-06-quantpf_dify_app.sql（或 _seed_full.sql）
-- =====================================================================

-- 1) 目录菜单
INSERT INTO sys_menu(menu_id, menu_name, parent_id, order_num, path, component, query_param,
                     is_frame, is_cache, menu_type, visible, status, perms, icon,
                     create_dept, create_by, create_time, update_by, update_time, remark)
VALUES (2129000000000000020, '集成配置', 1761400000000000001, 12, 'integration', NULL, '',
        1, 0, 'M', '0', '0', NULL, 'tool', 103, 1, NOW(), NULL, NULL, '第三方集成配置目录')
ON DUPLICATE KEY UPDATE menu_name = VALUES(menu_name), parent_id = VALUES(parent_id),
                        menu_type = 'M', visible = '0', status = '0', update_time = NOW();

-- 2) Dify 应用挂到该目录下（菜单 + 按钮 parent_id 一并跟随，按钮暂为不存在的父不影响）
UPDATE sys_menu SET parent_id = 2129000000000000020, order_num = 1, update_time = NOW()
 WHERE menu_id = 2129000000000000100;

-- 3) 角色授权：凡已拥有「Dify 应用」的角色，补上目录菜单（避免出现空目录）
INSERT INTO sys_role_menu(role_id, menu_id)
SELECT DISTINCT r.role_id, 2129000000000000020
  FROM sys_role_menu r
 WHERE r.menu_id = 2129000000000000100
   AND NOT EXISTS (SELECT 1 FROM sys_role_menu x
                    WHERE x.role_id = r.role_id AND x.menu_id = 2129000000000000020);

-- 4) 核对输出
SELECT menu_id, menu_name, parent_id, menu_type, path, component, order_num
  FROM sys_menu
 WHERE menu_id IN (1761400000000000001, 2129000000000000020, 2129000000000000100)
 ORDER BY parent_id, order_num;
