-- V1_42_0  REPORT 人工审核（详设 §3.7 / §6.11）
-- 目的：REPORT 与 BRIEF 均可进入人工审核；拒绝后不可下载；增加 pending_since（补传计时起点）、
--       review_since（审核 SLA 计时起点）、review_reopen_count（受控退回重审次数，上限 3）。
-- 前置：quantpf_research_seminar_artifact 已存在（V1_29_0/V1_31_0）；0 行。
-- 回滚：恢复 ck_rsa_human_review 为 (kind='BRIEF' OR human_review_state='PENDING')，
--       删除 idx_rsa_task_sha/idx_rsa_task_version/idx_rsa_pending_review/idx_rsa_pending_since/idx_rsa_review_since、
--       ck_rsa_reopen_count、pending_since、review_since、review_reopen_count；
--       回滚前确认无 kind='REPORT' 且 human_review_state<>'PENDING' 的行。
-- 说明：artifact_version 既有定义为 VARCHAR(64) ascii_bin NOT NULL（V1_23_0），本轮不新增、不修改；
--       只接受 [A-Za-z0-9._:-]{1,64}，禁止以数值传递或做数值比较。

ALTER TABLE quantpf_research_seminar_artifact
  ADD COLUMN pending_since DATETIME(3) NULL
    COMMENT '首次进入 PENDING_UPLOAD 的时间（UTC）；固定取首条 received_at，版本更新不得覆盖' AFTER received_at,
  ADD COLUMN review_since DATETIME(3) NULL
    COMMENT '首次进入 human_review_state=PENDING 的时间（UTC）；审核 SLA 计时起点，除受控退回重审（reopenForReview，限 3 次）外，任何更新不得覆盖' AFTER pending_since,
  ADD COLUMN review_reopen_count TINYINT UNSIGNED NOT NULL DEFAULT 0
    COMMENT '受控退回重审次数（reopenForReview）；上限 3，达上限后仅允许 reanalyze 或归档' AFTER review_since,
  ADD CONSTRAINT ck_rsa_reopen_count CHECK (review_reopen_count <= 3),
  ADD KEY idx_rsa_task_sha (task_id, sha256),
  ADD KEY idx_rsa_task_version (task_id, artifact_version),
  ADD KEY idx_rsa_pending_review (task_id, kind, human_review_state),
  ADD KEY idx_rsa_pending_since (state, pending_since),
  ADD KEY idx_rsa_review_since (human_review_state, review_since);

-- 同名 CHECK 必须先 DROP 再 ADD
ALTER TABLE quantpf_research_seminar_artifact DROP CHECK ck_rsa_human_review;

ALTER TABLE quantpf_research_seminar_artifact
  ADD CONSTRAINT ck_rsa_human_review CHECK (
    human_review_state IN ('PENDING','APPROVED','REJECTED')
    AND (kind IN ('BRIEF','REPORT') OR human_review_state='PENDING')
  );

-- review_reopen_count 取值约束：CHECK (review_reopen_count <= 3)，命名 ck_rsa_reopen_count。
-- 每次 reopenForReview 以 WHERE review_reopen_count < 3 做 CAS 自增；达上限不再允许退回重审。
-- 加列而非数审计行：审计记录保留 90 天后归档，计数不能依赖可被清理的数据。
