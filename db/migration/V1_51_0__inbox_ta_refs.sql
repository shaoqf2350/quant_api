-- PS-2（TA 回调）：integration_inbox 的引用约束放宽到 TA 批次口径。
--
-- 背景：V1_37_0 给 quantpf_research_integration_inbox 增加 ta_batch_id/tas_code 时，
-- 漏改 V1_24_0 的 ck_rii_refs —— 该约束要求 PENDING/SENT 行的 task_id/execution_id/snapshot_id
-- 三列全非空。旧 Dify 回调的报文带 executionId/snapshotId，所以成立；
-- TA PS-2 的报文没有这两个 ID（TA 侧执行单元是 ta_batch，不是 seminar execution），
-- 于是 ACCEPTED→PENDING、IGNORED_STALE→SENT 必然撞 CHECK。
--
-- 判据用 ta_batch_id+tas_code（与 V1_37_0 的 ck_rii_ta_pair / uk_rii_ta_item_seq 同源），
-- 不用 event_type（自由文本，靠字符串分流脆弱）。旧链路分支保持不变：
-- 未挂 TA 批次的行仍必须三引用齐全，UNMATCHED_EXECUTION 隔离语义不削弱。
--
-- MySQL 不允许同一 ALTER 中 DROP 与 ADD 同名约束，故拆两条语句。
-- 回滚：
--   ALTER TABLE quantpf_research_integration_inbox DROP CHECK ck_rii_refs;
--   ALTER TABLE quantpf_research_integration_inbox ADD CONSTRAINT ck_rii_refs CHECK (
--       status IN ('QUARANTINED','DEAD')
--       OR (task_id IS NOT NULL AND execution_id IS NOT NULL AND snapshot_id IS NOT NULL));

ALTER TABLE quantpf_research_integration_inbox DROP CHECK ck_rii_refs;

ALTER TABLE quantpf_research_integration_inbox ADD CONSTRAINT ck_rii_refs CHECK (
    status IN ('QUARANTINED','DEAD')
    OR (task_id IS NOT NULL AND execution_id IS NOT NULL AND snapshot_id IS NOT NULL)
    OR (task_id IS NOT NULL AND ta_batch_id IS NOT NULL AND tas_code IS NOT NULL)
);