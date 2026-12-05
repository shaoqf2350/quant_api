-- V1_43_0  HMAC key 轮换（详设 §3.8）
-- 目的：按 DIFY_TA/TA_PS/PS_TA 三个正常作用域与 QPF_TA 应急作用域管理 key；
--       secret_ref 只存 Secret/环境变量引用，不存明文；支持 ACTIVE→RETIRED/REVOKED 与过渡窗口。
-- 前置：无。旧静态 key 可继续使用，直到本表登记 ACTIVE key。
-- 回滚：删除表；回滚前确认无 key 引用，已发出的 key 由双方配置回退，库内不留明文。

CREATE TABLE quantpf_research_integration_key (
    key_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '公开 KEY_ID',
    environment VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '环境',
    provider VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '提供方',
    channel VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'DIFY_TA/TA_PS/PS_TA/QPF_TA',
    algorithm VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'HMAC-SHA256',
    secret_ref VARCHAR(256) NOT NULL COMMENT 'Secret/环境变量引用，不存明文',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
    valid_from DATETIME(3) NOT NULL,
    valid_to DATETIME(3) NULL,
    create_by BIGINT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    update_by BIGINT NULL,
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    remark VARCHAR(500) NULL,
    PRIMARY KEY (key_id),
    KEY idx_rik_scope (environment, provider, channel, status),
    CONSTRAINT ck_rik_channel CHECK (channel IN ('DIFY_TA','TA_PS','PS_TA','QPF_TA')),
    CONSTRAINT ck_rik_status CHECK (status IN ('ACTIVE','RETIRED','REVOKED')),
    CONSTRAINT ck_rik_algorithm CHECK (algorithm = 'HMAC-SHA256'),
    CONSTRAINT ck_rik_valid CHECK (valid_to IS NULL OR valid_to > valid_from),
    CONSTRAINT ck_rik_secret_ref CHECK (CHAR_LENGTH(TRIM(secret_ref)) BETWEEN 1 AND 256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='集成 HMAC 密钥作用域与轮换';
