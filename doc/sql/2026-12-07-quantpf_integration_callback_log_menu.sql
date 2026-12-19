-- =====================================================================
-- 「集成回调日志」只读页菜单（幂等）
--   目标结构：系统管理(1761400000000000001) → 集成配置(2129000000000000020)
--              → Dify 应用(…0100) / 集成回调日志(…0200)
--   配套后端：QuantpfIntegrationCallbackLogController
--   配套前端：views/quant/integration/callbackLog/index.vue
--   执行顺序：2026-12-06-quantpf_dify_app_menu_group.sql 之后
-- =====================================================================

-- 1) 页面菜单（C）+ 查询按钮（F）
INSERT INTO sys_menu(menu_id, menu_name, parent_id, order_num, path, component, query_param,
                     is_frame, is_cache, menu_type, visible, status, perms, icon,
                     create_dept, create_by, create_time, update_by, update_time, remark)
VALUES (2129000000000000200, '集成回调日志', 2129000000000000020, 2, 'callback-log',
        'quant/integration/callbackLog/index', '', 1, 0, 'C', '0', '0',
        'quant:integration:callbackLog:list', 'documentation',
        103, 1, NOW(), NULL, NULL, 'PS-1/PS-2 回调收件箱只读排障，不提供任何写操作')
ON DUPLICATE KEY UPDATE menu_name = VALUES(menu_name), parent_id = VALUES(parent_id),
                        order_num = VALUES(order_num), path = VALUES(path),
                        component = VALUES(component), perms = VALUES(perms),
                        menu_type = 'C', visible = '0', status = '0', update_time = NOW();

INSERT INTO sys_menu(menu_id, menu_name, parent_id, order_num, path, component, query_param,
                     is_frame, is_cache, menu_type, visible, status, perms, icon,
                     create_dept, create_by, create_time, update_by, update_time, remark)
VALUES (2129000000000000201, '查询', 2129000000000000200, 1, '', NULL, '',
        1, 0, 'F', '0', '0', 'quant:integration:callbackLog:query', '#',
        103, 1, NOW(), NULL, NULL, '查看回调详情（含脱敏报文）')
ON DUPLICATE KEY UPDATE menu_name = VALUES(menu_name), parent_id = VALUES(parent_id),
                        perms = VALUES(perms), menu_type = 'F', visible = '0',
                        status = '0', update_time = NOW();

-- 2) 角色授权：凡已拥有「集成配置」目录或「Dify 应用」的角色，补上页面 + 按钮
INSERT INTO sys_role_menu(role_id, menu_id)
SELECT DISTINCT r.role_id, m.menu_id
  FROM sys_role_menu r
  CROSS JOIN (SELECT 2129000000000000200 AS menu_id
              UNION ALL SELECT 2129000000000000201) m
 WHERE r.menu_id IN (2129000000000000020, 2129000000000000100)
   AND NOT EXISTS (SELECT 1 FROM sys_role_menu x
                    WHERE x.role_id = r.role_id AND x.menu_id = m.menu_id);

-- 3) 核对输出
SELECT menu_id, menu_name, parent_id, menu_type, path, component, perms, order_num
  FROM sys_menu
 WHERE menu_id IN (2129000000000000020, 2129000000000000100,
                   2129000000000000200, 2129000000000000201)
 ORDER BY parent_id, order_num;
