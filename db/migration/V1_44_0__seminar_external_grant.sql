-- V1_44_0  外发授权审批审计（详设 §3.9）
-- 目的：任务级外发授权、快照接收方、用途、有效期、审批人、撤销原因落库；
--       任务级 external_research_allowed 由审批事务写入。
-- 前置：V1_34_0 已应用；quantpf_research_seminar_task / _snapshot 已存在。
-- 回滚：删除表；回滚前先撤销所有 AUTHORIZED 授权，并把 seminar_task.external_research_allowed 置 0。

CREATE TABLE quantpf_research_seminar_external_grant (
    pk_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    snapshot_id BIGINT NOT NULL,
    market_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    asset_class VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    grant_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recipient_environment VARCHAR(32) NOT NULL,
    recipient_provider VARCHAR(64) NOT NULL,
    recipient_principal VARCHAR(128) NOT NULL,
    allowed_uses VARCHAR(255) NOT NULL COMMENT '逗号分隔：D0_D25,PS1,PS2',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
      COMMENT 'PENDING/AUTHORIZED/REVOKED/EXPIRED',
    expires_at DATETIME(3) NOT NULL,
    reviewed_by BIGINT NULL,
    reviewed_at DATETIME(3) NULL,
    revoke_reason VARCHAR(500) NULL,
    create_by BIGINT NOT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rseg_grant (grant_id),
    UNIQUE KEY uk_rseg_scope (task_id, snapshot_id, market_code, asset_class, recipient_provider, recipient_principal),
    KEY idx_rseg_status (status, expires_at),
    CONSTRAINT fk_rseg_task FOREIGN KEY (task_id) REFERENCES quantpf_research_seminar_task (pk_id),
    CONSTRAINT fk_rseg_snapshot FOREIGN KEY (task_id, snapshot_id)
      REFERENCES quantpf_research_seminar_snapshot (task_id, pk_id),
    CONSTRAINT ck_rseg_grant CHECK (REGEXP_LIKE(grant_id, '^[A-Za-z0-9._:-]{1,128}$', 'c')),
    CONSTRAINT ck_rseg_status CHECK (status IN ('PENDING','AUTHORIZED','REVOKED','EXPIRED')),
    CONSTRAINT ck_rseg_review CHECK (
      (status = 'PENDING' AND reviewed_by IS NULL AND reviewed_at IS NULL)
      OR (status IN ('AUTHORIZED','REVOKED','EXPIRED') AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL)
    ),
    CONSTRAINT ck_rseg_revoke CHECK (status <> 'REVOKED' OR (revoke_reason IS NOT NULL AND CHAR_LENGTH(TRIM(revoke_reason)) > 0)),
    CONSTRAINT ck_rseg_expiry CHECK (expires_at > create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='研讨外发授权审批与审计';

-- 复合外键依赖父表既有索引 uk_rsnp_task_id (task_id, pk_id)，无需为父表新增索引。
