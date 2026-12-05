-- V1_37_0  ta_batch 与 outbox/inbox（详设 §3.2）
-- 目的：一个 PCode 一行批次；outbox 的 TA-1 事件用 ta_batch_id、execution_id 可空；inbox 增 ta_batch_id/tas_code；
--       Dify 调用留痕增批次与 grant 字段。
-- 前置：task/subject 已存在；outbox.execution_id 无空值；历史 inbox 两列为 NULL。
-- 回滚：先删 uk_rii_ta_item_seq、ck_rii_ta_pair、三表新增列与索引，再删 ta_batch 表；确认无批次引用与未完成 outbox。

CREATE TABLE quantpf_research_seminar_ta_batch (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    task_id BIGINT NOT NULL COMMENT '研讨任务ID',
    pcode VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'PCode=task_code',
    market VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'TA market code',
    analysis_date DATE NOT NULL COMMENT '市场本地分析日',
    as_of DATETIME(3) NOT NULL COMMENT '研究点时（UTC）',
    content_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'ta_content_hash',
    grant_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '外发授权ID',
    subject_count SMALLINT NOT NULL COMMENT '标的数 1-30',
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING'
      COMMENT 'PENDING/SUBMITTED/ACCEPTED/RUNNING/DONE/PARTIAL_FAILED/FAILED/TIMED_OUT/CANCELLED',
    dify_run_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'Dify task_id',
    accepted_at DATETIME(3) NULL COMMENT 'TA 受理时间（UTC）',
    last_reconciled_at DATETIME(3) NULL COMMENT '最近 TA-3 对账时间（UTC）；TA-2 查询不刷新',
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '稳定错误分类码',
    raw_status JSON NULL COMMENT 'TA 返回状态摘要（脱敏）',
    create_by BIGINT NULL COMMENT '创建人ID',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_by BIGINT NULL COMMENT '修改人ID',
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '修改时间（UTC）',
    remark VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rstb_pcode (pcode),
    UNIQUE KEY uk_rstb_task_market_date (task_id, market, analysis_date),
    KEY idx_rstb_status (status, last_reconciled_at),
    KEY idx_rstb_task_status (task_id, status),
    CONSTRAINT fk_rstb_task FOREIGN KEY (task_id) REFERENCES quantpf_research_seminar_task (pk_id),
    CONSTRAINT ck_rstb_pcode CHECK (REGEXP_LIKE(pcode, '^[0-9]{19}$', 'c')),
    CONSTRAINT ck_rstb_market CHECK (CHAR_LENGTH(TRIM(market)) BETWEEN 1 AND 32),
    CONSTRAINT ck_rstb_hash CHECK (REGEXP_LIKE(content_hash, '^[0-9a-f]{64}$', 'c')),
    CONSTRAINT ck_rstb_grant CHECK (REGEXP_LIKE(grant_id, '^[A-Za-z0-9._:-]{1,128}$', 'c')),
    CONSTRAINT ck_rstb_subjects CHECK (subject_count BETWEEN 1 AND 30),
    CONSTRAINT ck_rstb_status CHECK (status IN
      ('PENDING','SUBMITTED','ACCEPTED','RUNNING','DONE','PARTIAL_FAILED','FAILED','TIMED_OUT','CANCELLED')),
    CONSTRAINT ck_rstb_asof CHECK (as_of > TIMESTAMP('2000-01-01 00:00:00'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='一个 PCode 一条 TA 批次';

ALTER TABLE quantpf_research_integration_outbox
  MODIFY COLUMN execution_id BIGINT NULL COMMENT 'TA-1 批次事件可为空；由 ta_batch_id 承载',
  ADD COLUMN ta_batch_id BIGINT NULL COMMENT 'TA 批次ID；TA-1 事件必填' AFTER execution_id,
  ADD KEY idx_rio_ta_batch (ta_batch_id, status, next_retry_at);

ALTER TABLE quantpf_research_integration_inbox
  ADD COLUMN ta_batch_id BIGINT NULL COMMENT 'TA 批次ID；TA 事件必填' AFTER snapshot_id,
  ADD COLUMN tas_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'TA 标的执行编码' AFTER ta_batch_id,
  ADD UNIQUE KEY uk_rii_ta_item_seq (ta_batch_id, tas_code, event_sequence),
  ADD CONSTRAINT ck_rii_ta_pair CHECK (
    (ta_batch_id IS NULL AND tas_code IS NULL)
    OR (ta_batch_id IS NOT NULL AND tas_code IS NOT NULL)
  );

ALTER TABLE quantpf_dify_invocation
  ADD COLUMN seminar_task_id BIGINT NULL COMMENT '研讨任务ID' AFTER research_task_id,
  ADD COLUMN ta_batch_id BIGINT NULL COMMENT 'TA 批次ID' AFTER seminar_task_id,
  ADD COLUMN pcode CHAR(19) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'PCode' AFTER ta_batch_id,
  ADD COLUMN content_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'ta_content_hash' AFTER pcode,
  ADD COLUMN grant_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '外发授权ID' AFTER content_hash,
  ADD COLUMN action VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'created/exists' AFTER grant_id,
  ADD COLUMN items_count SMALLINT NULL COMMENT '返回标的数' AFTER action,
  ADD COLUMN tas_codes JSON NULL COMMENT '返回 TASCode 数组（脱敏）' AFTER items_count,
  ADD KEY idx_dify_invocation_batch (ta_batch_id),
  ADD KEY idx_dify_invocation_pcode (pcode);
