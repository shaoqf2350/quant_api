-- Grant the page/actions via existing role-menu administration after migration.
-- Do not silently ignore fixed ID collisions; no changes to existing routes or role grants.
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, menu_type, perms, icon, create_time, remark)
VALUES
(1761400000000002800, '智能体研讨会', 1761400000000002200, 21, 'seminar', 'quant/research/seminar/index', 'C', 'quant:research:seminar:list', 'documentation', UTC_TIMESTAMP(), '研讨任务：草稿、准备与审计'),
(1761400000000002801, '查看研讨', 1761400000000002800, 1, '', '', 'F', 'quant:research:seminar:view', '#', UTC_TIMESTAMP(), ''),
(1761400000000002802, '创建研讨', 1761400000000002800, 2, '', '', 'F', 'quant:research:seminar:create', '#', UTC_TIMESTAMP(), ''),
(1761400000000002803, '编辑研讨', 1761400000000002800, 3, '', '', 'F', 'quant:research:seminar:edit', '#', UTC_TIMESTAMP(), ''),
(1761400000000002804, '准备研讨', 1761400000000002800, 4, '', '', 'F', 'quant:research:seminar:prepare', '#', UTC_TIMESTAMP(), ''),
(1761400000000002805, '推送研讨', 1761400000000002800, 5, '', '', 'F', 'quant:research:seminar:dispatch', '#', UTC_TIMESTAMP(), ''),
(1761400000000002806, '取消研讨', 1761400000000002800, 6, '', '', 'F', 'quant:research:seminar:cancel', '#', UTC_TIMESTAMP(), ''),
(1761400000000002807, '归档研讨', 1761400000000002800, 7, '', '', 'F', 'quant:research:seminar:archive', '#', UTC_TIMESTAMP(), ''),
(1761400000000002808, '删除研讨', 1761400000000002800, 8, '', '', 'F', 'quant:research:seminar:delete', '#', UTC_TIMESTAMP(), ''),
(1761400000000002809, '恢复研讨', 1761400000000002800, 9, '', '', 'F', 'quant:research:seminar:restore', '#', UTC_TIMESTAMP(), ''),
(1761400000000002810, '复制研讨', 1761400000000002800, 10, '', '', 'F', 'quant:research:seminar:copy', '#', UTC_TIMESTAMP(), ''),
(1761400000000002811, '查看研讨产物', 1761400000000002800, 11, '', '', 'F', 'quant:research:seminar:artifact:view', '#', UTC_TIMESTAMP(), ''),
(1761400000000002812, '下载研讨产物', 1761400000000002800, 12, '', '', 'F', 'quant:research:seminar:artifact:download', '#', UTC_TIMESTAMP(), '');
