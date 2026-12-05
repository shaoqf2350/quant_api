-- V1_45_0  D0 数据集就绪（详设 §3.10）
-- 目的：D0 readiness 读取本表；按 market + scope_type + scope_id + dataset_code + as_of 唯一；
--       会员未开时写 NOT_READY（不填 0、不造样例）。
-- 前置：无。
-- 回滚：删除表；D0 回退为读取实时探测结果，不改变任何业务数据。

CREATE TABLE quantpf_research_dataset_readiness (
    pk_id BIGINT NOT NULL,
    market_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'MARKET/INSTRUMENT',
    scope_id BIGINT NOT NULL COMMENT 'MARKET=0；INSTRUMENT=instrument.pk_id',
    dataset_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    as_of DATETIME(3) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
      COMMENT 'READY/PARTIAL/NOT_READY/NOT_APPLICABLE',
    coverage_from DATE NULL,
    coverage_to DATE NULL,
    record_count BIGINT NULL,
    missing_reason VARCHAR(500) NULL,
    source_id BIGINT NULL,
    version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rdr_scope (market_code, scope_type, scope_id, dataset_code, as_of),
    KEY idx_rdr_status (status, as_of),
    CONSTRAINT ck_rdr_scope CHECK (
      (scope_type = 'MARKET' AND scope_id = 0)
      OR (scope_type = 'INSTRUMENT' AND scope_id > 0)
    ),
    CONSTRAINT ck_rdr_status CHECK (status IN ('READY','PARTIAL','NOT_READY','NOT_APPLICABLE')),
    CONSTRAINT ck_rdr_coverage CHECK (
      (coverage_from IS NULL AND coverage_to IS NULL)
      OR (coverage_from IS NOT NULL AND coverage_to IS NOT NULL AND coverage_to >= coverage_from)
    ),
    CONSTRAINT ck_rdr_missing CHECK (
      status IN ('READY','NOT_APPLICABLE')
      OR (missing_reason IS NOT NULL AND CHAR_LENGTH(TRIM(missing_reason)) > 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='D0 数据集就绪标记';
