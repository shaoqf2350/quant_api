-- V1_46_0  筛选因子注册表（详设 §3.11）
-- 目的：D0–D25 与筛选只使用已登记因子；未登记或不满足资产类/时间框/算子/null 策略的因子拒绝，不默认 PASS。
-- 前置：无。
-- 回滚：删除表；回退时仅保留 stock.volume_percentile 可用，期货因子一律 DEFER。

CREATE TABLE quantpf_research_factor_definition (
    pk_id BIGINT NOT NULL,
    factor_code VARCHAR(64) NOT NULL,
    rule_version VARCHAR(32) NOT NULL,
    asset_classes VARCHAR(255) NOT NULL COMMENT '逗号分隔，如 STOCK,FUTURES',
    timeframe VARCHAR(16) NOT NULL COMMENT 'DAY/WEEK/MONTH',
    unit VARCHAR(32) NULL,
    required_fields JSON NOT NULL,
    allowed_operators VARCHAR(128) NOT NULL COMMENT 'GT/GTE/LT/LTE/EQ/BETWEEN/PERCENTILE',
    null_policy VARCHAR(16) NOT NULL COMMENT 'DEFER/REJECT',
    source_capability VARCHAR(64) NULL COMMENT 'D# 或数据能力编码',
    enabled TINYINT NOT NULL DEFAULT 0,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rfd_code_ver (factor_code, rule_version),
    KEY idx_rfd_enabled (enabled, asset_classes, timeframe),
    CONSTRAINT ck_rfd_enabled CHECK (enabled IN (0,1)),
    CONSTRAINT ck_rfd_null CHECK (null_policy IN ('DEFER','REJECT')),
    CONSTRAINT ck_rfd_fields CHECK (JSON_TYPE(required_fields) = 'ARRAY'),
    CONSTRAINT ck_rfd_assets CHECK (CHAR_LENGTH(TRIM(asset_classes)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='筛选因子注册表';
