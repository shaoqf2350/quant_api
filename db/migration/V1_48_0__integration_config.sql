-- V1_48_0  外部集成配置主档（详设 §2.12）
-- 目的：把 LLM 供应商、数据源凭证、工作流入口、外部智能体地址统一成"可配置项"，
--       支持同组多条、默认项唯一、启停切换、生效时间窗，避免改代码/改环境变量才能换模型。
-- 范围：只存配置与引用，不存密钥明文（密钥走 env:/file: 引用，与 quantpf_research_integration_key 同口径）。
-- 前置：无。
-- 回滚：删除表；删除前确认无 enabled=1 的记录被运行时代码读取（读不到会 fail-closed 而非静默降级）。

CREATE TABLE quantpf_research_integration_config (
    pk_id BIGINT NOT NULL,
    environment VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
      COMMENT 'TEST/PROD；同组配置按环境隔离',
    config_group VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
      COMMENT 'LLM/DATA_SOURCE/WORKFLOW/EXTERNAL_AGENT',
    config_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
      COMMENT '组内唯一标识，如 deepseek/tushare/dify-workflow/tradingagents',
    display_name VARCHAR(128) NOT NULL COMMENT '展示名',
    base_url VARCHAR(512) NULL COMMENT '接入地址；LLM 为 API base，工作流为完整 URL',
    api_style VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL
      COMMENT 'openai-compatible/anthropic-compatible/native',
    model_name VARCHAR(128) NULL COMMENT '模型标识，如 deepseek-chat；非 LLM 组可为空',
    api_key_ref VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin NULL
      COMMENT 'secret 引用：env:VAR / file:/path；禁止明文',
    api_key_hint VARCHAR(16) NULL COMMENT '密钥末 4 位，仅供人工核对是哪一把',
    enabled TINYINT(1) NOT NULL DEFAULT 0 COMMENT '1=允许使用；0=仅留档',
    is_default TINYINT(1) NOT NULL DEFAULT 0 COMMENT '同环境同组唯一默认项',
    applied_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT'
      COMMENT 'DRAFT/APPLIED/DISABLED；APPLIED=已同步到实际生效系统（如 Dify 模型供应商）',
    applied_at DATETIME(3) NULL COMMENT '同步到生效系统的时间（UTC）',
    applied_by BIGINT NULL COMMENT '执行同步的人',
    extra_json JSON NULL COMMENT '非通用参数（温度、超时、兼容开关等）',
    effective_from DATETIME(3) NULL COMMENT '生效起（UTC，含）',
    effective_to DATETIME(3) NULL COMMENT '生效止（UTC，不含）；NULL=长期',
    create_by BIGINT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    update_by BIGINT NULL,
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) ON UPDATE CURRENT_TIMESTAMP(3),
    remark VARCHAR(500) NULL,
    -- 生成列：仅"启用且为默认"的行参与唯一约束；禁用行不受限，便于留档多条
    default_scope VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin
      GENERATED ALWAYS AS (
        CASE WHEN enabled = 1 AND is_default = 1
             THEN CONCAT(environment, '|', config_group) ELSE NULL END
      ) STORED COMMENT '默认项唯一性载体',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_ric_code (environment, config_group, config_code),
    UNIQUE KEY uk_ric_default (default_scope),
    KEY idx_ric_pick (environment, config_group, enabled, is_default),
    CONSTRAINT ck_ric_group CHECK (config_group IN ('LLM','DATA_SOURCE','WORKFLOW','EXTERNAL_AGENT')),
    CONSTRAINT ck_ric_style CHECK (api_style IS NULL OR api_style IN
      ('openai-compatible','anthropic-compatible','native')),
    CONSTRAINT ck_ric_flag CHECK (enabled IN (0,1) AND is_default IN (0,1)),
    CONSTRAINT ck_ric_applied CHECK (applied_status IN ('DRAFT','APPLIED','DISABLED')),
    CONSTRAINT ck_ric_keyref CHECK (api_key_ref IS NULL OR api_key_ref LIKE 'env:%' OR api_key_ref LIKE 'file:%'),
    CONSTRAINT ck_ric_window CHECK (effective_to IS NULL OR effective_from IS NULL OR effective_to > effective_from)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='外部集成配置主档（LLM/数据源/工作流/外部智能体）';

-- 初始留档：DeepSeek（默认关闭，等联调前再启用）
INSERT INTO quantpf_research_integration_config
  (pk_id, environment, config_group, config_code, display_name, base_url, api_style, model_name,
   api_key_ref, api_key_hint, enabled, is_default, applied_status, extra_json, remark)
VALUES
  (1761400000000029001, 'TEST', 'LLM', 'deepseek', 'DeepSeek（OpenAI 兼容）',
   'https://api.deepseek.com/v1', 'openai-compatible', 'deepseek-chat',
   'env:QPF_LLM_DEEPSEEK_API_KEY', 'f4f4', 0, 0, 'DRAFT',
   JSON_OBJECT('temperature', 0.3, 'max_tokens', 4096, 'timeoutMs', 120000),
   '留档；启用前须先同步到 Dify 模型供应商并回填 applied_*');

INSERT INTO quantpf_research_integration_config
  (pk_id, environment, config_group, config_code, display_name, base_url, api_style, model_name,
   api_key_ref, api_key_hint, enabled, is_default, applied_status, extra_json, remark)
VALUES
  (1761400000000029002, 'TEST', 'DATA_SOURCE', 'tushare', 'Tushare Pro',
   'https://api.tushare.pro', 'native', NULL,
   'env:QPF_TUSHARE_TOKEN', NULL, 0, 0, 'DRAFT',
   JSON_OBJECT('membership', 'free', 'rateLimitPerMin', 200),
   '留档；token 待提供；会员档位待定');
