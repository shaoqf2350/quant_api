-- V1_36_0  TASCode 最小落点（详设 V1.3.3-IMPL-1.1 §3.1）
-- 目的：subject 落 TASCode/提供方/环境/TA 状态/状态更新时间/最大事件序列；不引入 dispatch/item 表。
-- 前置：quantpf_research_seminar_subject 已存在（V1_23_0）；历史 tas_code 全 NULL；无 (ta_provider,ta_environment,tas_code) 重复。
-- 回滚：先删 uk_rss_ta_code、idx_rss_ta_status、三个 CHECK，再删六列；回滚前确认无 TA 运行中任务。

ALTER TABLE quantpf_research_seminar_subject
  ADD COLUMN tas_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL
    COMMENT 'TA 生成的标的执行编码；QuantPF 只保存' AFTER screening_result,
  ADD COLUMN ta_provider VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
    COMMENT 'TA 提供方；与 tas_code 同时出现' AFTER tas_code,
  ADD COLUMN ta_environment VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL
    COMMENT 'TA 环境；与 tas_code 同时出现' AFTER ta_provider,
  ADD COLUMN ta_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL
    COMMENT 'QUEUED/RUNNING/DONE/FAILED/TIMED_OUT/UNKNOWN' AFTER ta_environment,
  ADD COLUMN ta_updated_at DATETIME(3) NULL
    COMMENT 'TA 状态最近更新时间（UTC）' AFTER ta_status,
  ADD COLUMN last_event_sequence BIGINT NULL
    COMMENT '该 TASCode 已接受的最大 PS-2 eventSequence；跨 attempt 保留' AFTER ta_updated_at,
  ADD CONSTRAINT ck_rss_tas_code CHECK (
    tas_code IS NULL OR REGEXP_LIKE(tas_code, '^[A-Za-z0-9_-]{1,24}$', 'c')
  ),
  ADD CONSTRAINT ck_rss_last_event_seq CHECK (last_event_sequence IS NULL OR last_event_sequence >= 0),
  ADD CONSTRAINT ck_rss_tas_state CHECK (
    (tas_code IS NULL AND ta_provider IS NULL AND ta_environment IS NULL
      AND ta_status IS NULL AND ta_updated_at IS NULL AND last_event_sequence IS NULL)
    OR
    (tas_code IS NOT NULL AND ta_provider IS NOT NULL AND ta_environment IS NOT NULL
      AND ta_status IN ('QUEUED','RUNNING','DONE','FAILED','TIMED_OUT','UNKNOWN')
      AND ta_updated_at IS NOT NULL)
  ),
  ADD UNIQUE KEY uk_rss_ta_code (ta_provider, ta_environment, tas_code),
  ADD KEY idx_rss_ta_status (task_id, ta_status);
