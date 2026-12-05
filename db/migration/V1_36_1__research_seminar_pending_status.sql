-- V1_36_1  PENDING 业务状态迁移（详设 §3.13）
-- 目的：seminar_task.status 增加 PENDING；PENDING 非终态，finished_at/outcome/archived_at 必为 NULL；只能由人工审核退出。
-- 前置：历史状态只有 DRAFT/PREPARING/DISCUSSING/FINISHED/ARCHIVED；无 status='PENDING' 行；无 outcome 非空且 finished_at 为空的行。
-- 回滚：确认无 status='PENDING' 行后，删 idx_rst_pending_review、ck_rst_pending，恢复三个原 CHECK 定义。
-- 注意：同名 CHECK 必须先 DROP 再 ADD，不能在同一条 ALTER 内重复声明。

ALTER TABLE quantpf_research_seminar_task DROP CHECK ck_rst_status;
ALTER TABLE quantpf_research_seminar_task DROP CHECK ck_rst_terminal;
ALTER TABLE quantpf_research_seminar_task DROP CHECK ck_rst_discussing;

ALTER TABLE quantpf_research_seminar_task
  ADD CONSTRAINT ck_rst_status CHECK (
    status IN ('DRAFT','PREPARING','DISCUSSING','PENDING','FINISHED','ARCHIVED')
  ),
  ADD CONSTRAINT ck_rst_terminal CHECK (
    (status IN ('DRAFT','PREPARING','DISCUSSING','PENDING')
      AND outcome IS NULL AND finished_at IS NULL AND archived_at IS NULL)
    OR
    (status = 'FINISHED'
      AND outcome IS NOT NULL AND finished_at IS NOT NULL AND archived_at IS NULL)
    OR
    (status = 'ARCHIVED'
      AND outcome IS NOT NULL AND finished_at IS NOT NULL AND archived_at IS NOT NULL
      AND archived_at >= finished_at)
  ),
  ADD CONSTRAINT ck_rst_discussing CHECK (
    status NOT IN ('DISCUSSING','PENDING')
    OR (preparation_status = 'READY' AND discussion_started_at IS NOT NULL)
  ),
  ADD CONSTRAINT ck_rst_pending CHECK (
    status <> 'PENDING'
    OR (preparation_status = 'READY'
        AND discussion_started_at IS NOT NULL
        AND outcome IS NULL
        AND finished_at IS NULL
        AND archived_at IS NULL)
  ),
  ADD KEY idx_rst_pending_review (status, update_time);

-- PENDING 进入：由 SeminarResultIngestion 在同一事务内执行
-- UPDATE quantpf_research_seminar_task
-- SET status='PENDING', finished_at=NULL, outcome=NULL, archived_at=NULL,
--     row_version=row_version+1, update_time=UTC_TIMESTAMP(3)
-- WHERE pk_id=? AND status='DISCUSSING' AND del_flag=0;
-- PENDING 退出（通过/拒绝）：由 SeminarReviewFinalizer 执行，写 status='FINISHED' 与 outcome；
-- 其他 Service 不得写 PENDING→FINISHED。
