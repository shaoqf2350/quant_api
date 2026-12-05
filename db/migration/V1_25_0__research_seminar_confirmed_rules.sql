-- 用户确认的研讨会约束补充；MySQL 8.0.20+。
-- 先确认没有与新约束冲突的已有行；不自动清理或改写历史数据。
CREATE TABLE quantpf_research_seminar_preparation_attempt (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    task_id BIGINT NOT NULL COMMENT '研讨任务ID',
    attempt_no INT NOT NULL COMMENT '任务内准备尝试序号；每次明确发起的准备或重试递增',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/SUCCEEDED/FAILED/CANCELLED',
    snapshot_id BIGINT NULL COMMENT '仅成功时关联正式快照；与快照及当前任务指针同事务提交',
    started_at DATETIME(3) NULL COMMENT '准备开始时间（UTC）',
    finished_at DATETIME(3) NULL COMMENT '准备结束时间（UTC）',
    failure_stage VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '失败阶段，例如 SUBJECT_RESOLUTION/MARKET_DATA/AUTHORIZATION',
    failure_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '稳定失败分类码',
    failure_summary VARCHAR(1000) NULL COMMENT '简要脱敏失败原因，不保存行情、材料正文或凭据',
    create_by BIGINT NULL COMMENT '准备命令操作者ID',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '准备命令创建时间（UTC）',
    update_by BIGINT NULL COMMENT '修改人ID',
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '状态更新审计时间（UTC）',
    remark VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rspa_task_attempt (task_id, attempt_no),
    UNIQUE KEY uk_rspa_snapshot (snapshot_id),
    CONSTRAINT fk_rspa_task FOREIGN KEY (task_id) REFERENCES quantpf_research_seminar_task (pk_id),
    CONSTRAINT fk_rspa_snapshot FOREIGN KEY (task_id, snapshot_id) REFERENCES quantpf_research_seminar_snapshot (task_id, pk_id),
    CONSTRAINT ck_rspa_attempt_no CHECK (attempt_no >= 1),
    CONSTRAINT ck_rspa_lifecycle CHECK (
        (status = 'PENDING' AND started_at IS NULL AND finished_at IS NULL) OR
        (status = 'RUNNING' AND started_at IS NOT NULL AND finished_at IS NULL) OR
        (status IN ('SUCCEEDED','FAILED') AND started_at IS NOT NULL AND finished_at IS NOT NULL AND finished_at >= started_at) OR
        (status = 'CANCELLED' AND finished_at IS NOT NULL AND (started_at IS NULL OR finished_at >= started_at))
    ),
    CONSTRAINT ck_rspa_snapshot CHECK ((status = 'SUCCEEDED' AND snapshot_id IS NOT NULL) OR (status <> 'SUCCEEDED' AND snapshot_id IS NULL)),
    CONSTRAINT ck_rspa_failure CHECK (
        (status = 'FAILED' AND failure_stage IS NOT NULL AND CHAR_LENGTH(TRIM(failure_stage)) > 0 AND failure_code IS NOT NULL AND CHAR_LENGTH(TRIM(failure_code)) > 0 AND failure_summary IS NOT NULL AND CHAR_LENGTH(TRIM(failure_summary)) > 0) OR
        (status <> 'FAILED' AND failure_stage IS NULL AND failure_code IS NULL AND failure_summary IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研讨准备每次尝试的简要审计与成功快照关联';

-- 同一执行、同一环境/来源的 REPORT 必须有外部报告 ID；同一外部报告版本
-- 可由不同执行分别引用，引用不传播访问权限。非 REPORT 不能占用报告 ID。
ALTER TABLE quantpf_research_seminar_artifact
    ADD CONSTRAINT ck_rsa_report_identity CHECK ((kind = 'REPORT' AND external_report_id IS NOT NULL) OR (kind <> 'REPORT' AND external_report_id IS NULL)),
    ADD UNIQUE KEY uk_rsa_execution_report_ver (execution_id, environment, external_system, external_report_id, artifact_version);

-- 入站幂等由请求体 eventId 派生，不要求发送方提供第二个幂等键。
-- 保留既有列及其索引，限制两个列按字节相等；不影响出站幂等键。
ALTER TABLE quantpf_research_integration_inbox
    ADD CONSTRAINT ck_rii_event_idem CHECK (CAST(idempotency_key AS BINARY) = CAST(event_id AS BINARY));
