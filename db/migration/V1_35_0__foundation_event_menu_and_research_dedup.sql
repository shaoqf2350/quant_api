-- Fix first-module navigation on both menu seed orders. Historical event IDs may belong to research pages.
START TRANSACTION;

INSERT INTO sys_menu (menu_id,menu_name,parent_id,order_num,path,component,menu_type,visible,status,perms,icon,create_time,remark)
SELECT 1761400000000002350,'事件',root.menu_id,6,'event','quant/event/index','C','0','0','quant:instrument:list','bell',UTC_TIMESTAMP(),'公司行为与合约事件菜单'
FROM sys_menu root
WHERE root.menu_id=1761400000000002000 AND root.parent_id=0 AND root.menu_type='M' AND root.path='quant'
  AND NOT EXISTS (SELECT 1 FROM sys_menu e WHERE e.parent_id=root.menu_id AND e.menu_type='C'
      AND e.path='event' AND e.component='quant/event/index');

-- Retain existing event and button IDs (and their role mappings) on installs that seeded the event page first.
INSERT INTO sys_menu (menu_id,menu_name,parent_id,order_num,menu_type,visible,status,perms,icon,create_time,remark)
SELECT 1761400000000002351,'事件维护',e.menu_id,1,'F','0','0','quant:instrument:edit','#',UTC_TIMESTAMP(),'事件维护沿用标的编辑权限'
FROM sys_menu e
WHERE e.menu_id IN (1761400000000002300,1761400000000002350) AND e.parent_id=1761400000000002000
  AND e.menu_type='C' AND e.path='event' AND e.component='quant/event/index'
  AND NOT EXISTS (SELECT 1 FROM sys_menu b WHERE b.parent_id=e.menu_id AND b.menu_type='F' AND b.perms='quant:instrument:edit');

-- Only deduplicate exact legacy entries. Do not match the event page/button occupying the same historical IDs.
CREATE TEMPORARY TABLE qpf_v135_dupe (old_id BIGINT PRIMARY KEY, canonical_id BIGINT NOT NULL);
INSERT INTO qpf_v135_dupe (old_id,canonical_id)
SELECT legacy.menu_id, canonical.menu_id
FROM sys_menu legacy
JOIN sys_menu canonical ON canonical.menu_id=CASE legacy.menu_id
    WHEN 1761400000000002300 THEN 1761400000000002309
    WHEN 1761400000000002301 THEN 1761400000000002310 END
  AND canonical.parent_id=legacy.parent_id AND canonical.menu_type=legacy.menu_type
  AND canonical.path=legacy.path AND canonical.component=legacy.component AND canonical.perms=legacy.perms
  AND canonical.status='0' AND canonical.visible='0'
WHERE legacy.parent_id=1761400000000002200 AND legacy.menu_type='C' AND legacy.status='0'
  AND ((legacy.menu_id=1761400000000002300 AND legacy.path='news-chain' AND legacy.component='quant/research/index' AND legacy.perms='quant:news:list')
    OR (legacy.menu_id=1761400000000002301 AND legacy.path='brief' AND legacy.component='quant/research/brief/index' AND legacy.perms='quant:research:brief:list'));

-- Preserve only prior grants to the same page; no grant to roles that had neither entry.
INSERT INTO sys_role_menu (role_id,menu_id)
SELECT DISTINCT rm.role_id,d.canonical_id FROM sys_role_menu rm JOIN qpf_v135_dupe d ON d.old_id=rm.menu_id
LEFT JOIN sys_role_menu existing ON existing.role_id=rm.role_id AND existing.menu_id=d.canonical_id
WHERE existing.menu_id IS NULL;

UPDATE sys_menu child JOIN qpf_v135_dupe d ON d.old_id=child.parent_id
SET child.parent_id=d.canonical_id,child.update_time=UTC_TIMESTAMP();

-- Keep retired rows for audit, but exclude them from navigation and permission queries.
UPDATE sys_menu legacy JOIN qpf_v135_dupe d ON d.old_id=legacy.menu_id
SET legacy.menu_name=CONCAT(legacy.menu_name,'（旧入口停用）'),legacy.visible='1',legacy.status='1',
    legacy.remark=CONCAT('重复入口已停用，正式菜单 ID：',d.canonical_id),legacy.update_time=UTC_TIMESTAMP();

DROP TEMPORARY TABLE qpf_v135_dupe;
COMMIT;
