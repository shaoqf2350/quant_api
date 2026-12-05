-- V1_53_0__research_seminar_ta_menu.sql
-- menu_id 从 …2814 起（…2813 已被 V1_29_0 占用），parent 1761400000000002800，order 14–18。
INSERT IGNORE INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,menu_type,perms,icon,
    create_time,remark)
VALUES
(1761400000000002814,'查询 TA 状态',1761400000000002800,14,'','','F','quant:research:seminar:ta:query','#',
 UTC_TIMESTAMP(),'TA-2 单批状态查询'),
(1761400000000002815,'触发对账',1761400000000002800,15,'','','F','quant:research:seminar:ta:reconcile','#',
 UTC_TIMESTAMP(),'TA-3 手动触发对账'),
(1761400000000002816,'修复 TA 标的',1761400000000002800,16,'','','F','quant:research:seminar:ta:repair','#',
 UTC_TIMESTAMP(),'TA-4 修复（5C 使用，本次先建）'),
(1761400000000002817,'TA 异常列表',1761400000000002800,17,'','','F','quant:research:seminar:ta:anomaly:view','#',
 UTC_TIMESTAMP(),'TA-3 异常列表'),
(1761400000000002818,'忽略 TA 异常',1761400000000002800,18,'','','F','quant:research:seminar:ta:anomaly:ignore','#',
 UTC_TIMESTAMP(),'TA-3 忽略异常');