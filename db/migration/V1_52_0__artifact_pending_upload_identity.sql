-- PS-2 占位产物（PENDING_UPLOAD）：放行 external_report_id 为空的 REPORT 行。
--
-- 背景：V1_25_0 的 ck_rsa_report_identity 要求 kind='REPORT' 时 external_report_id 非空；
-- 但 PS-2 的 reportPending=true 先建占位行，此时我方还没有任何外部报告 ID（真值要等
-- TA 补传 PS-1 才产生）。IMPL-2.8 只核了 ck_rsa_keys（允许 NULL），漏了这条约束。
--
-- 判据用 oss_id 而不是 state：
--   占位行（无存储对象）允许空；一旦挂上存储对象（含 AVAILABLE，ck_rsa_available 已保证
--   AVAILABLE ⇒ oss_id 非空）就强制非空，原意图不削弱；占位行后续转 FAILED/QUARANTINED
--   仍无 oss_id，依然合法，不会二次撞。
--
-- 唯一键已核：uk_rsa_execution_report_ver 的 execution_id 在 TA 链路恒 NULL（MySQL 多 NULL 不互斥），
-- idx_rsa_external_report 是普通 KEY，均不冲突。
--
-- 回滚：
--   ALTER TABLE quantpf_research_seminar_artifact DROP CHECK ck_rsa_report_identity;
--   ALTER TABLE quantpf_research_seminar_artifact ADD CONSTRAINT ck_rsa_report_identity CHECK (
--       (kind = 'REPORT' AND external_report_id IS NOT NULL)
--       OR (kind <> 'REPORT' AND external_report_id IS NULL));

ALTER TABLE quantpf_research_seminar_artifact DROP CHECK ck_rsa_report_identity;

ALTER TABLE quantpf_research_seminar_artifact ADD CONSTRAINT ck_rsa_report_identity CHECK (
    (kind <> 'REPORT' AND external_report_id IS NULL)
    OR (kind = 'REPORT' AND external_report_id IS NOT NULL)
    OR (kind = 'REPORT' AND oss_id IS NULL)
);