-- =============================================================================
-- V1_58_0 文件导入（P10）菜单与按钮权限
--
-- 背景（2026-12-13 用户要求）：
--   「P10 前端页面要加菜单」——手工文件导入通道必须有可点进去的入口，
--   否则用户只能靠记路由直接敲地址，等于没交付。
--
-- 本脚本在既有「价值数据中心(1761400000000002000)」下新增：
--   1) 页面菜单：文件导入  quant/import/index  perms=quant:kline:import
--        上传 CSV / JSON / XLSX 行情文件，先 dry-run 看报告，确认后再入库。
--        页面顶部固定提示「成交额单位：万元」（全系统统一口径）。
--   2) 三个按钮：下载模板 / 试运行 / 确认入库
--
-- 权限码说明：
--   后端 QuantKlineImportController 只校验 `quant:kline:import` 一个码，
--   三个按钮共用同一权限码（不额外造细分码，避免后端校验与前端按钮不一致）。
--
-- 幂等：全部用 INSERT ... WHERE NOT EXISTS（按 menu_id 判重），可重复执行。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN (1761400000000002971..2974);
--       DELETE FROM sys_menu      WHERE menu_id IN (1761400000000002971..2974);
-- =============================================================================

-- ---------- 1. 页面菜单：文件导入 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002971, '文件导入', 1761400000000002000, 10, 'import', 'quant/import/index', 1, 0,
       'C', '0', '0', 'quant:kline:import', 'upload', 1761000000000000100, 1, NOW(),
       '手工导入K线(CSV/JSON/XLSX)：先dry-run看报告再确认入库；成交额单位统一万元'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002971);

-- ---------- 2. 按钮：下载模板 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002972, '下载模板', 1761400000000002971, 1, '', '', 1, 0,
       'F', '0', '0', 'quant:kline:import', '#', 1761000000000000100, 1, NOW(),
       '查看/下载导入模板表头（instrument_code,trade_date,open,high,low,close,volume,turnover,...）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002972);

-- ---------- 3. 按钮：试运行（dry-run） ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002973, '试运行导入', 1761400000000002971, 2, '', '', 1, 0,
       'F', '0', '0', 'quant:kline:import', '#', 1761000000000000100, 1, NOW(),
       '只解析不入库：返回有效/非法行数、将新增/已存在/未登记标的、逐行错误明细与sha256'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002973);

-- ---------- 4. 按钮：确认入库 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_dept, create_by, create_time, remark)
SELECT 1761400000000002974, '确认入库', 1761400000000002971, 3, '', '', 1, 0,
       'F', '0', '0', 'quant:kline:import', '#', 1761000000000000100, 1, NOW(),
       '携带dry-run返回的sha256正式写库；已存在的(标的,周期,交易日)一律跳过，不覆盖原生数据'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002974);

-- ---------- 授权给 superadmin ----------
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1761300000000000001, m.menu_id FROM sys_menu m
WHERE m.menu_id IN (1761400000000002971, 1761400000000002972,
                    1761400000000002973, 1761400000000002974)
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm
                  WHERE rm.role_id = 1761300000000000001 AND rm.menu_id = m.menu_id);
