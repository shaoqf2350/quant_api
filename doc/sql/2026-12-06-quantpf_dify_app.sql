-- Dify 应用配置表（2026-12-06）
CREATE TABLE IF NOT EXISTS quantpf_dify_app (
  pk_id          BIGINT       NOT NULL COMMENT '主键（雪花）',
  app_code       VARCHAR(32)  NOT NULL COMMENT '应用编码，与 DifyAppType 对齐',
  app_name       VARCHAR(64)  NOT NULL COMMENT '应用名称（与 Dify 一致）',
  app_mode       VARCHAR(32)  NOT NULL COMMENT 'Dify mode: chat/agent-chat/advanced-chat/workflow/completion',
  base_url       VARCHAR(255) NOT NULL COMMENT '对方地址（含端口与 /v1）',
  api_key_ref    VARCHAR(128) NOT NULL COMMENT '密钥引用：env:NAME 或 file:/path（禁明文）',
  api_key_hint   VARCHAR(32)  NULL     COMMENT '密钥后 4 位，仅用于辨识',
  enabled        CHAR(1)      NOT NULL DEFAULT 'Y' COMMENT 'Y 启用 / N 停用',
  timeout_ms     INT          NOT NULL DEFAULT 30000 COMMENT '读超时（毫秒）',
  usage_scope    VARCHAR(16)  NOT NULL DEFAULT 'QPF' COMMENT '使用方：QPF/TA',
  direction      VARCHAR(8)   NOT NULL DEFAULT 'OUT' COMMENT '方向：OUT 我方出站 / IN 对方入站',
  last_probe_at  DATETIME     NULL     COMMENT '最近一次自检时间',
  last_probe_status VARCHAR(8) NULL    COMMENT 'OK/FAIL',
  last_probe_message VARCHAR(255) NULL COMMENT '自检结果摘要（脱敏）',
  remark         VARCHAR(255) NULL,
  create_by      BIGINT NULL, create_time DATETIME NULL,
  update_by      BIGINT NULL, update_time DATETIME NULL,
  del_flag       CHAR(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (pk_id),
  UNIQUE KEY uk_dify_app_code (app_code, del_flag)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Dify 应用配置';

INSERT INTO quantpf_dify_app(pk_id,app_code,app_name,app_mode,base_url,api_key_ref,api_key_hint,enabled,timeout_ms,usage_scope,direction,remark,create_time,update_time)
VALUES
 (2129000000000000001,'agent','我的量化机器人','agent-chat','http://127.0.0.1:3000/v1','env:DIFY_AGENT_API_KEY','eog37','Y',30000,'QPF','OUT','系统主界面右下角 AI 会话使用',NOW(),NOW()),
 (2129000000000000002,'workflow','QPF-TA桥接工作流','workflow','http://127.0.0.1:3000/v1','env:QPF_DIFY_API_KEY',NULL,'Y',60000,'QPF','OUT','readiness/market.bars 推送使用',NOW(),NOW())
ON DUPLICATE KEY UPDATE app_name=VALUES(app_name), base_url=VALUES(base_url), api_key_ref=VALUES(api_key_ref), update_time=NOW();

-- 菜单：系统管理 / 集成配置 / Dify 应用（父级 2129000000000000020 = 集成配置，须先执行 ..._menu_group.sql）
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,query_param,is_frame,is_cache,menu_type,visible,status,perms,icon,create_dept,create_by,create_time,update_by,update_time,remark)
VALUES (2129000000000000100,'Dify 应用',2129000000000000020,1,'dify-app','quant/dify/app/index','',1,0,'C','0','0','quant:dify:app:list','guide',103,1,NOW(),NULL,NULL,'Dify 应用配置管理')
ON DUPLICATE KEY UPDATE menu_name=VALUES(menu_name), parent_id=VALUES(parent_id), component=VALUES(component), visible='0', update_time=NOW();