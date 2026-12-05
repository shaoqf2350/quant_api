-- V1_47_1  TA 异常（详设 §3.12 表 3-40）
-- 目的：TA-3 对账差异落库（状态不一致/产物缺失/推送缺失/序列断档），供异常列表与受控退回重审使用。
-- 说明：本表不属于 D0–D25，只服务 TA-3 异常列表。
-- 前置：V1_37_0 已应用（ta_batch_id 语义来自 ta_batch）。
-- 回滚：删除表；回滚前确认无 OPEN/REPAIRING 异常，差异只写日志。

CREATE TABLE quantpf_research_ta_anomaly (
    pk_id BIGINT NOT NULL,
    ta_batch_id BIGINT NOT NULL COMMENT 'TA 批次',
    tas_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'TASCode',
    anomaly_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
      COMMENT 'STATUS_MISMATCH/ARTIFACT_MISSING/PUSH_MISSING/SEQUENCE_GAP',
    detail JSON NOT NULL COMMENT '差异详情',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'OPEN'
      COMMENT 'OPEN/REPAIRING/RESOLVED/IGNORED',
    detected_at DATETIME(3) NOT NULL COMMENT '发现时间（UTC）',
    resolved_at DATETIME(3) NULL COMMENT '解决时间（UTC）',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_ta_anomaly (ta_batch_id, tas_code, anomaly_type, detected_at),
    KEY idx_ta_anomaly_batch (status, ta_batch_id),
    KEY idx_ta_anomaly_detected (status, detected_at),
    CONSTRAINT ck_taa_type CHECK (anomaly_type IN
      ('STATUS_MISMATCH','ARTIFACT_MISSING','PUSH_MISSING','SEQUENCE_GAP')),
    CONSTRAINT ck_taa_status CHECK (status IN ('OPEN','REPAIRING','RESOLVED','IGNORED')),
    CONSTRAINT ck_taa_tas_code CHECK (tas_code IS NULL OR REGEXP_LIKE(tas_code, '^[A-Za-z0-9_-]{1,24}$', 'c')),
    CONSTRAINT ck_taa_detail CHECK (JSON_TYPE(detail) = 'OBJECT'),
    CONSTRAINT ck_taa_resolved CHECK (
      status IN ('OPEN','REPAIRING') OR resolved_at IS NOT NULL
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='TA-3 对账差异与异常列表';
