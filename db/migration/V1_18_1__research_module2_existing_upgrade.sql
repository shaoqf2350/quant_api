-- =====================================================================
-- QuantPF 模块二「研究与候选发现」：既有 4 表升级（V1_18_1）
-- 依据《详设_2_研究与候选发现详细设计方案_代码落地指导文档.md》§1.4
-- 内容：
--   1) quantpf_research_task   加列（研究问题/周期/入口/执行路由/队列/通知等）+ 状态机对齐详设_2 §19.2
--   2) quantpf_ai_research_draft 加列（草稿种类/调用关联/运行元数据/校验明细/人工复核）
--   3) quantpf_research_event / quantpf_event_evidence 小幅补齐
--   4) 全部补齐统一审计字段（create_by/create_time/update_by/update_time/remark，置列尾；决策 J4：BIGINT）
-- 纪律：不修改历史迁移；先 UPDATE 迁移状态数据，再重建 CHECK
-- =====================================================================

-- ---------------------------------------------------------------
-- 1. quantpf_research_task：加列
-- ---------------------------------------------------------------
ALTER TABLE quantpf_research_task
    ADD COLUMN research_question  VARCHAR(500)  NULL COMMENT '研究问题（引导式输入≤3项之一）' AFTER task_type,
    ADD COLUMN research_period    VARCHAR(16)   NULL COMMENT '研究周期 SHORT/MEDIUM/LONG（详设2 §4.4）' AFTER research_question,
    ADD COLUMN entry_type         VARCHAR(32)   NULL COMMENT '候选入口 EVENT_NEWS/STOCK_FUNDAMENTAL/COMMODITY_SUPPLY_DEMAND/PRICE_VOLUME' AFTER research_period,
    ADD COLUMN asset_type         VARCHAR(16)   NULL COMMENT '资产类型 STOCK/FUTURES/SPOT' AFTER entry_type,
    ADD COLUMN instrument_refs    VARCHAR(1000) NULL COMMENT '标的/合约引用（模块一身份ID，逗号分隔）' AFTER subject_refs,
    ADD COLUMN as_of_time         DATETIME      NULL COMMENT '研究时点（点时冻结基准）' AFTER snapshot_id,
    ADD COLUMN snapshot_refs      VARCHAR(500)  NULL COMMENT '行情/量价特征快照ID引用' AFTER as_of_time,
    ADD COLUMN dify_app_type      VARCHAR(32)   NULL COMMENT 'Dify 应用类型 workflow/agent/chatflow' AFTER snapshot_refs,
    ADD COLUMN schema_version     VARCHAR(32)   NULL COMMENT '输出 Schema 版本' AFTER prompt_version,
    ADD COLUMN agent_required     TINYINT       NOT NULL DEFAULT 0 COMMENT '是否需要 TradingAgents 深度研究（Dify 判定回写）' AFTER schema_version,
    ADD COLUMN execution_route    VARCHAR(32)   NOT NULL DEFAULT 'DIFY_STANDARD' COMMENT 'DIFY_STANDARD/DIFY_FALLBACK_DIRECT（详设0 §5.12.1）' AFTER agent_required,
    ADD COLUMN priority           INT           NOT NULL DEFAULT 5 COMMENT '队列优先级（小者先）' AFTER execution_route,
    ADD COLUMN timeout_seconds    INT           NULL COMMENT '整体超时秒（默认按 Workflow Profile 60~180s）' AFTER priority,
    ADD COLUMN max_retry          INT           NOT NULL DEFAULT 2 COMMENT '有界重试上限' AFTER timeout_seconds,
    ADD COLUMN retry_count        INT           NOT NULL DEFAULT 0 COMMENT '已重试次数' AFTER max_retry,
    ADD COLUMN queued_at          DATETIME      NULL COMMENT '入队时间' AFTER retry_count,
    ADD COLUMN started_at         DATETIME      NULL COMMENT '开始执行时间' AFTER queued_at,
    ADD COLUMN finished_at        DATETIME      NULL COMMENT '结束时间（执行耗时=finished-started）' AFTER started_at,
    ADD COLUMN notify_channels    VARCHAR(64)   NULL COMMENT '通知渠道 SSE,EMAIL（逗号分隔）' AFTER finished_at,
    ADD COLUMN notify_status      VARCHAR(16)   NULL COMMENT '通知状态 PENDING/SENT/PARTIAL/SKIPPED' AFTER notify_channels,
    ADD COLUMN cancel_reason      VARCHAR(255)  NULL COMMENT '取消原因' AFTER notify_status;

-- 审计五字段补齐（置列尾；create_time/update_time 已存在，只补 create_by/update_by/remark）
ALTER TABLE quantpf_research_task
    ADD COLUMN create_by BIGINT       NULL COMMENT '创建人ID（sys_user.user_id；系统任务为 NULL）',
    ADD COLUMN update_by BIGINT       NULL COMMENT '修改人ID',
    ADD COLUMN remark    VARCHAR(500) NULL COMMENT '备注';

-- 状态机对齐详设_2 §19.2：先迁数据再重建 CHECK
UPDATE quantpf_research_task SET status = 'CREATED'      WHERE status = 'NEW';
UPDATE quantpf_research_task SET status = 'COMPLETED'    WHERE status = 'SUCCEEDED';
UPDATE quantpf_research_task SET status = 'NEEDS_REVIEW' WHERE status = 'PENDING_REVIEW';
UPDATE quantpf_research_task SET status = 'CANCELLED'    WHERE status = 'CANCELED';
UPDATE quantpf_research_task SET status = 'RETRYABLE'    WHERE status = 'RETRYING';
ALTER TABLE quantpf_research_task DROP CHECK ck_research_task_status;
ALTER TABLE quantpf_research_task ADD CONSTRAINT ck_research_task_status CHECK (status IN
    ('CREATED','CONTEXT_PREPARED','QUEUED','RUNNING','DRAFT_RECEIVED','VALIDATING','RESEARCHING','COMPLETED',
     'WAITING_FOR_INPUT','RETRYABLE','NEEDS_REVIEW','FAILED','CANCELLED','EXPIRED'));

CREATE INDEX idx_research_task_period ON quantpf_research_task (research_period, status);
CREATE INDEX idx_research_task_route  ON quantpf_research_task (execution_route, status);
CREATE INDEX idx_research_task_entry  ON quantpf_research_task (entry_type, create_time);

-- ---------------------------------------------------------------
-- 2. quantpf_ai_research_draft：加列（详设_2 §9.4 输出保留清单）
-- ---------------------------------------------------------------
ALTER TABLE quantpf_ai_research_draft
    ADD COLUMN draft_kind              VARCHAR(32) NOT NULL DEFAULT 'DIFY' COMMENT '草稿种类 DIFY/TA_DEBATE/TA_RISK/BRIEF' AFTER research_task_id,
    ADD COLUMN invocation_id           BIGINT      NULL COMMENT '关联 quantpf_dify_invocation.pk_id' AFTER run_id,
    ADD COLUMN agent_run_id            VARCHAR(64) NULL COMMENT 'TradingAgents runId（按需存在）' AFTER invocation_id,
    ADD COLUMN workflow_version        VARCHAR(32) NULL COMMENT 'Workflow 版本' AFTER model_version,
    ADD COLUMN prompt_version          VARCHAR(32) NULL COMMENT 'Prompt 版本' AFTER workflow_version,
    ADD COLUMN schema_version          VARCHAR(32) NULL COMMENT '输出 Schema 版本' AFTER prompt_version,
    ADD COLUMN model_name              VARCHAR(64) NULL COMMENT '模型名称' AFTER schema_version,
    ADD COLUMN tokens_used             INT         NULL COMMENT 'Token 消耗' AFTER model_name,
    ADD COLUMN duration_ms             BIGINT      NULL COMMENT '执行耗时（毫秒）' AFTER tokens_used,
    ADD COLUMN finished_at             DATETIME    NULL COMMENT '完成时间' AFTER duration_ms,
    ADD COLUMN prediction_draft        TEXT        NULL COMMENT '条件式预测草稿（JSON，详设2 §9.3）' AFTER counter_questions,
    ADD COLUMN follow_up_data_required TEXT        NULL COMMENT '待补数据（JSON）' AFTER prediction_draft,
    ADD COLUMN validation_result       TEXT        NULL COMMENT '六重校验逐项结果（JSON）' AFTER validation_status,
    ADD COLUMN validation_error_code   VARCHAR(64) NULL COMMENT 'SCHEMA_INVALID/SOURCE_UNRESOLVED/CLAIM_UNVERIFIED/TIME_VISIBILITY_INVALID/AUTHORIZATION_BLOCKED/SUBJECT_UNRESOLVED/CONFLICTED' AFTER validation_result,
    ADD COLUMN review_status           VARCHAR(16) NOT NULL DEFAULT 'NONE' COMMENT '人工复核 NONE/PENDING/APPROVED/REJECTED' AFTER validation_error_code,
    ADD COLUMN reviewer_id             BIGINT      NULL COMMENT '复核人ID' AFTER review_status,
    ADD COLUMN reviewed_at             DATETIME    NULL COMMENT '复核时间' AFTER reviewer_id;

ALTER TABLE quantpf_ai_research_draft
    ADD COLUMN create_by   BIGINT       NULL COMMENT '创建人ID',
    ADD COLUMN update_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    ADD COLUMN update_by   BIGINT       NULL COMMENT '修改人ID',
    ADD COLUMN remark      VARCHAR(500) NULL COMMENT '备注';

CREATE INDEX idx_draft_invocation ON quantpf_ai_research_draft (invocation_id);
CREATE INDEX idx_draft_kind       ON quantpf_ai_research_draft (draft_kind, validation_status);

-- ---------------------------------------------------------------
-- 3. quantpf_research_event / quantpf_event_evidence：小幅补齐
-- ---------------------------------------------------------------
ALTER TABLE quantpf_research_event
    ADD COLUMN thesis_id BIGINT NULL COMMENT '首条关联解释ID（回溯用）' AFTER status;
ALTER TABLE quantpf_research_event
    ADD COLUMN create_by BIGINT       NULL COMMENT '创建人ID',
    ADD COLUMN update_by BIGINT       NULL COMMENT '修改人ID',
    ADD COLUMN remark    VARCHAR(500) NULL COMMENT '备注';

ALTER TABLE quantpf_event_evidence
    ADD COLUMN material_id      BIGINT      NULL COMMENT '模块一材料ID' AFTER source_id,
    ADD COLUMN material_version VARCHAR(32) NULL COMMENT '材料版本（详设2 §10.2 引用绑定版本）' AFTER material_id;
ALTER TABLE quantpf_event_evidence
    ADD COLUMN create_by   BIGINT       NULL COMMENT '创建人ID',
    ADD COLUMN update_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    ADD COLUMN update_by   BIGINT       NULL COMMENT '修改人ID',
    ADD COLUMN remark      VARCHAR(500) NULL COMMENT '备注';
