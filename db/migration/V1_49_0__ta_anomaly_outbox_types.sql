-- V1_49_0  ta_anomaly 增加 outbox 死信类型（详设 §3.12 表 3-40、§6.6 第 8 条）
-- 目的：outbox 进入 DEAD/QUARANTINED 时，TaBatchFailureCloser 需要写入
--       OUTBOX_DEAD / OUTBOX_QUARANTINED；原 ck_taa_type 仅允许 TA-3 的 4 个差异类型。
-- 规则：只扩不缩——原 4 个类型保持不变；OUTBOX_* 只由 TaBatchFailureCloser 写，TA-3 仍只写原 4 个。
-- 前置：表中无 OUTBOX_DEAD/OUTBOX_QUARANTINED 行（旧 CHECK 本就禁止）。
-- 回滚：先确认无这两类行，DROP 后按原 4 值重建（两条语句，同名 CHECK 不可同条 DROP+ADD）。
--   DELETE FROM quantpf_research_ta_anomaly WHERE anomaly_type IN ('OUTBOX_DEAD','OUTBOX_QUARANTINED');
--   ALTER TABLE quantpf_research_ta_anomaly DROP CHECK ck_taa_type;
--   ALTER TABLE quantpf_research_ta_anomaly ADD CONSTRAINT ck_taa_type CHECK (anomaly_type IN
--     ('STATUS_MISMATCH','ARTIFACT_MISSING','PUSH_MISSING','SEQUENCE_GAP'));

ALTER TABLE quantpf_research_ta_anomaly DROP CHECK ck_taa_type;

ALTER TABLE quantpf_research_ta_anomaly
  ADD CONSTRAINT ck_taa_type CHECK (anomaly_type IN
    ('STATUS_MISMATCH','ARTIFACT_MISSING','PUSH_MISSING','SEQUENCE_GAP','OUTBOX_DEAD','OUTBOX_QUARANTINED'));