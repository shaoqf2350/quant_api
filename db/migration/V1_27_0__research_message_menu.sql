-- Message Center role grants are deliberately not copied from news or brief.
-- Grant the page plus the required action permissions to the intended roles explicitly.
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_time, remark)
VALUES (1761400000000002360,'消息中心',1761400000000002200,10,'message','quant/research/message/index','N','N','C','0','0',
        'quant:research:message:list','message',UTC_TIMESTAMP(),'消息中心动态路由');
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_time)
VALUES
 (1761400000000002361,'消息查看',1761400000000002360,1,'','','N','N','F','0','0','quant:research:message:view','#',UTC_TIMESTAMP()),
 (1761400000000002362,'消息新增',1761400000000002360,2,'','','N','N','F','0','0','quant:research:message:create','#',UTC_TIMESTAMP()),
 (1761400000000002363,'消息修订',1761400000000002360,3,'','','N','N','F','0','0','quant:research:message:edit','#',UTC_TIMESTAMP()),
 (1761400000000002364,'消息发布',1761400000000002360,4,'','','N','N','F','0','0','quant:research:message:publish','#',UTC_TIMESTAMP()),
 (1761400000000002365,'消息撤回',1761400000000002360,5,'','','N','N','F','0','0','quant:research:message:withdraw','#',UTC_TIMESTAMP()),
 (1761400000000002366,'消息逻辑删除',1761400000000002360,6,'','','N','N','F','0','0','quant:research:message:delete','#',UTC_TIMESTAMP());
