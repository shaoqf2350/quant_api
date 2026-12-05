-- V1_50_0  artifact 支持 TA-1 批次路径（详设 §3.16、§5.7 落库字段表）
-- 目的：TA-1 链路只有 ta_batch、不建 execution 行，原 execution_id NOT NULL + 复合 FK
--       使 PS-1 上传无法落库；且 artifact 缺 tas_code，§5.8 的
--       GET /reports/{PCode}/{TASCode} 无法定位产物。两件事同份迁移解决。
-- 前置：V1_37_0 已建 ta_batch；artifact 现有行 execution_id 均非空（满足 ck_rsa_source 前半段）。
-- 影响：新增 uk_rsa_batch_tas_ver —— 旧 uk 在 execution_id IS NULL 时不生效（多 NULL 不互斥），
--       不加则同一标的可插无数行；fk_rsa_execution 保留不动（NULL 时按 MATCH SIMPLE 跳过）。
-- 回滚前置：确认无 ta_batch 路径的行
--   SELECT COUNT(*) FROM quantpf_research_seminar_artifact WHERE ta_batch_id IS NOT NULL;  -- 必须为 0
-- 回滚：
--   ALTER TABLE quantpf_research_seminar_artifact
--     DROP CHECK ck_rsa_source,
--     DROP FOREIGN KEY fk_rsa_batch,
--     DROP INDEX uk_rsa_batch_tas_ver,
--     DROP INDEX idx_rsa_batch,
--     DROP COLUMN tas_code,
--     DROP COLUMN ta_batch_id,
--     MODIFY COLUMN execution_id BIGINT NOT NULL COMMENT '来源执行ID；复合FK保证同任务';

ALTER TABLE quantpf_research_seminar_artifact
  MODIFY COLUMN execution_id BIGINT NULL COMMENT '来源执行ID；TA-1 批次路径为空',
  ADD COLUMN ta_batch_id BIGINT NULL COMMENT 'TA 批次ID；TA-1 路径必填' AFTER execution_id,
  ADD COLUMN tas_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'TA 标的执行编码；TA-1 路径必填' AFTER ta_batch_id,
  ADD UNIQUE KEY uk_rsa_batch_tas_ver (ta_batch_id, tas_code, kind, artifact_version),
  ADD KEY idx_rsa_batch (ta_batch_id, state),
  ADD CONSTRAINT fk_rsa_batch FOREIGN KEY (ta_batch_id) REFERENCES quantpf_research_seminar_ta_batch (pk_id),
  ADD CONSTRAINT ck_rsa_source CHECK (
    (execution_id IS NOT NULL AND ta_batch_id IS NULL AND tas_code IS NULL)
    OR (execution_id IS NULL AND ta_batch_id IS NOT NULL AND tas_code IS NOT NULL));