-- =====================================================================
-- QuantPF 模块二「研究与候选发现」：新增 17 张表（V1_19_0）
-- 依据《详设_2_研究与候选发现详细设计方案_代码落地指导文档.md》§1.5
-- 约定：
--   1) 主键 pk_id BIGINT（雪花，应用层发号，禁用 auto_increment）
--   2) 每表列末尾统一审计五字段：create_by/create_time/update_by/update_time/remark（决策 J4：BIGINT）
--   3) 核心领域链保留 FK；高频日志表（invocation/debate_message/qa_log/notify_record）只建索引不建 FK
--   4) 版本化对象（研究卡/筛选运行）只增不改，历史不回写
-- =====================================================================

-- ---------------------------------------------------------------
-- ① quantpf_research_task_run：任务执行/重试记录（详设2 §21.1）
-- Dify 交互：每次调用前插入 run；SSE workflow_started 回填 run_id；重试新建 run_no 不覆盖
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_task_run (
    pk_id            BIGINT        NOT NULL COMMENT '主键（雪花ID）',
    research_task_id BIGINT        NOT NULL COMMENT '研究任务ID（quantpf_research_task.pk_id）',
    run_no           INT           NOT NULL COMMENT '第几次执行（从1起）',
    run_id           VARCHAR(128)  NULL COMMENT 'Dify runId（SSE started 回填）',
    invocation_id    BIGINT        NULL COMMENT '关联 quantpf_dify_invocation.pk_id',
    status           VARCHAR(32)   NOT NULL COMMENT 'QUEUED/RUNNING/PARTIAL/SUCCEEDED/FAILED/CANCELLED/TIMEOUT',
    started_at       DATETIME      NULL COMMENT '开始时间',
    finished_at      DATETIME      NULL COMMENT '结束时间',
    duration_ms      BIGINT        NULL COMMENT '耗时（毫秒）',
    error_code       VARCHAR(64)   NULL COMMENT '错误码',
    error_message    VARCHAR(1000) NULL COMMENT '错误信息',
    retry_of_run_id  BIGINT        NULL COMMENT '重试来源 run pk_id',
    execution_route  VARCHAR(32)   NOT NULL DEFAULT 'DIFY_STANDARD' COMMENT 'DIFY_STANDARD/DIFY_FALLBACK_DIRECT',
    create_by        BIGINT        NULL COMMENT '创建人ID',
    create_time      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by        BIGINT        NULL COMMENT '修改人ID',
    update_time      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark           VARCHAR(500)  NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_task_run (research_task_id, run_no),
    KEY idx_run_status (status, started_at),
    CONSTRAINT fk_task_run_task FOREIGN KEY (research_task_id) REFERENCES quantpf_research_task (pk_id),
    CONSTRAINT ck_task_run_status CHECK (status IN ('QUEUED','RUNNING','PARTIAL','SUCCEEDED','FAILED','CANCELLED','TIMEOUT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究任务执行/重试记录表';

-- ---------------------------------------------------------------
-- ② quantpf_dify_invocation：Dify 调用留痕（详设0 §5.10.2：先持久化后调用）
-- 高频日志表：不建 FK；关联链断环时输出永久停留 AI_DRAFT（详设0 §5.11）
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_dify_invocation (
    pk_id             BIGINT        NOT NULL COMMENT '主键（雪花ID）',
    invocation_id     VARCHAR(64)   NOT NULL COMMENT '本地调用ID（先于 Dify 调用生成）',
    request_id        VARCHAR(64)   NOT NULL COMMENT '请求ID（全链路关联）',
    idempotency_key   VARCHAR(128)  NOT NULL COMMENT '幂等键',
    research_task_id  BIGINT        NULL COMMENT '研究任务ID',
    task_type         VARCHAR(32)   NULL COMMENT '任务类型',
    dify_app_type     VARCHAR(32)   NULL COMMENT 'Dify 应用类型 workflow/agent/chatflow',
    workflow_name     VARCHAR(64)   NULL COMMENT 'Workflow 名称（映射配置键）',
    workflow_version  VARCHAR(32)   NULL COMMENT 'Workflow 版本',
    prompt_version    VARCHAR(32)   NULL COMMENT 'Prompt 版本',
    schema_version    VARCHAR(32)   NULL COMMENT '输出 Schema 版本',
    inputs_hash       CHAR(64)      NOT NULL COMMENT '输入 Envelope SHA-256（防篡改比对）',
    inputs_envelope   MEDIUMTEXT    NULL COMMENT '脱敏后的输入上下文（JSON）',
    dify_run_id       VARCHAR(128)  NULL COMMENT 'Dify runId',
    status            VARCHAR(32)   NOT NULL DEFAULT 'INITIATED' COMMENT 'INITIATED/STREAMING/FINISHED/ERROR/TIMEOUT',
    http_status       INT           NULL COMMENT 'HTTP 状态码',
    error_code        VARCHAR(64)   NULL COMMENT '错误码',
    error_body        TEXT          NULL COMMENT '错误响应体（截断保存）',
    tokens_used       INT           NULL COMMENT 'Token 消耗',
    duration_ms       BIGINT        NULL COMMENT '耗时（毫秒）',
    sse_event_count   INT           NULL COMMENT 'SSE 事件数',
    started_at        DATETIME      NULL COMMENT '发起时间',
    finished_at       DATETIME      NULL COMMENT '结束时间',
    create_by         BIGINT        NULL COMMENT '创建人ID',
    create_time       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by         BIGINT        NULL COMMENT '修改人ID',
    update_time       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark            VARCHAR(500)  NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_invocation_id (invocation_id),
    UNIQUE KEY uk_invocation_idem (idempotency_key),
    KEY idx_invocation_task (research_task_id),
    KEY idx_invocation_run (dify_run_id),
    KEY idx_invocation_status_time (status, create_time),
    CONSTRAINT ck_invocation_status CHECK (status IN ('INITIATED','STREAMING','FINISHED','ERROR','TIMEOUT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Dify 调用留痕表（先落库后调用）';

-- ---------------------------------------------------------------
-- ③ quantpf_agent_run：TradingAgents 运行记录（智能体分析页数据源）
-- PARTIAL 必须列明缺失角色，不得冒充完整辩论
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_agent_run (
    pk_id            BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    agent_run_id     VARCHAR(64)  NOT NULL COMMENT 'TA Adapter 返回 runId',
    invocation_id    BIGINT       NOT NULL COMMENT '经哪次 Dify 调用发起（quantpf_dify_invocation.pk_id）',
    research_task_id BIGINT       NOT NULL COMMENT '研究任务ID',
    research_mode    VARCHAR(32)  NOT NULL COMMENT 'DEBATE/RISK_DEBATE/DEEP_RESEARCH/EXPLAIN',
    max_rounds       INT          NOT NULL DEFAULT 2 COMMENT '一期辩论轮次上限=2（详设0 §5.10.3）',
    actual_rounds    INT          NULL COMMENT '实际辩论轮次',
    status           VARCHAR(32)  NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/PARTIAL/SUCCEEDED/FAILED/CANCELLED',
    roles_expected   VARCHAR(255) NULL COMMENT '期望角色清单（逗号分隔）',
    roles_completed  VARCHAR(255) NULL COMMENT '已完成角色清单',
    roles_missing    VARCHAR(255) NULL COMMENT '缺失角色清单（PARTIAL 必填）',
    model_metadata   TEXT         NULL COMMENT '各角色模型/版本（JSON）',
    tokens_used      INT          NULL COMMENT 'Token 消耗',
    duration_ms      BIGINT       NULL COMMENT '耗时（毫秒）',
    submitted_at     DATETIME     NULL COMMENT '提交时刻（界面展示）',
    started_at       DATETIME     NULL COMMENT '开始时间',
    finished_at      DATETIME     NULL COMMENT '完成时间',
    result_summary   TEXT         NULL COMMENT '共识/争议/未知项/最强反方/证伪条件汇总（JSON）',
    warnings         TEXT         NULL COMMENT '警告',
    create_by        BIGINT       NULL COMMENT '创建人ID',
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by        BIGINT       NULL COMMENT '修改人ID',
    update_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark           VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_agent_run (agent_run_id),
    KEY idx_agent_task (research_task_id),
    KEY idx_agent_status (status, submitted_at),
    CONSTRAINT ck_agent_run_status CHECK (status IN ('QUEUED','RUNNING','PARTIAL','SUCCEEDED','FAILED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='TradingAgents 多智能体运行记录表';

-- ---------------------------------------------------------------
-- ④ quantpf_agent_debate_message：多智能体角色发言明细（原文保真）
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_agent_debate_message (
    pk_id          BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    agent_run_pk   BIGINT       NOT NULL COMMENT 'quantpf_agent_run.pk_id',
    round_no       INT          NOT NULL COMMENT '辩论轮次',
    role_code      VARCHAR(32)  NOT NULL COMMENT 'FUNDAMENTAL/MARKET/NEWS/SENTIMENT/BULL/BEAR/RISK_CONSERVATIVE/RISK_NEUTRAL/RISK_AGGRESSIVE/RESEARCH_MANAGER',
    stance         VARCHAR(16)  NULL COMMENT 'BULLISH/BEARISH/NEUTRAL',
    content        MEDIUMTEXT   NOT NULL COMMENT '角色观点原文（不得被汇总层篡改）',
    citations      TEXT         NULL COMMENT '引用（JSON：materialRef+quote+version）',
    confidence_raw VARCHAR(32)  NULL COMMENT '模型自报置信度（仅展示，禁止作概率/仓位依据）',
    tokens_used    INT          NULL COMMENT 'Token 消耗',
    model_name     VARCHAR(64)  NULL COMMENT '模型名称',
    created_order  INT          NULL COMMENT '同轮内顺序',
    create_by      BIGINT       NULL COMMENT '创建人ID',
    create_time    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by      BIGINT       NULL COMMENT '修改人ID',
    update_time    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark         VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    KEY idx_debate_run (agent_run_pk, round_no, created_order),
    CONSTRAINT fk_debate_agent_run FOREIGN KEY (agent_run_pk) REFERENCES quantpf_agent_run (pk_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='多智能体角色发言明细表';

-- ---------------------------------------------------------------
-- ⑤ quantpf_research_claim：事实主张（详设2 §11.2；决策 J2：thesis_id 轻量关联）
-- claim 只由 Spring Boot 生成；Dify/TA 无写权限
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_claim (
    pk_id                BIGINT        NOT NULL COMMENT '主键（雪花ID）',
    claim_code           VARCHAR(64)   NOT NULL COMMENT '业务编码（雪花发号）',
    research_task_id     BIGINT        NOT NULL COMMENT '研究任务ID',
    draft_id             BIGINT        NULL COMMENT '来源 AI 草稿ID（AI 路径）',
    thesis_id            BIGINT        NULL COMMENT '归属解释ID（决策J2 轻量方案 1:N）',
    claim_type           VARCHAR(32)   NOT NULL COMMENT 'COMPANY_DISCLOSURE/MEDIA_REPORT/ANALYST_OPINION/MODEL_INFERENCE/DATA_DERIVED',
    statement            VARCHAR(2000) NOT NULL COMMENT '主张陈述',
    subject_type         VARCHAR(32)   NULL COMMENT '主体类型',
    subject_ref          BIGINT        NULL COMMENT '主体引用（公司/行业/商品/合约）',
    material_id          BIGINT        NULL COMMENT '模块一材料ID',
    material_version     VARCHAR(32)   NULL COMMENT '材料版本',
    quote_text           TEXT          NULL COMMENT '原文引用片段',
    quote_location       VARCHAR(255)  NULL COMMENT '引用位置',
    structured_field_ref VARCHAR(255)  NULL COMMENT '结构化数据字段引用（DATA_DERIVED 路径）',
    published_at         DATETIME      NULL COMMENT '发布时间',
    available_at         DATETIME      NULL COMMENT '系统可见时间',
    valid_from           DATETIME      NULL COMMENT '生效起',
    valid_to             DATETIME      NULL COMMENT '生效止',
    verification_status  VARCHAR(32)   NOT NULL DEFAULT 'PENDING_VERIFICATION' COMMENT '核验状态',
    verification_method  VARCHAR(32)   NULL COMMENT 'AUTO_RULE/CROSS_SOURCE/HUMAN',
    verifier_id          BIGINT        NULL COMMENT '核验人ID',
    review_reason        VARCHAR(500)  NULL COMMENT '核验理由',
    quality_status       VARCHAR(32)   NULL COMMENT '数据质量状态',
    authorization_status VARCHAR(32)   NULL COMMENT '授权状态',
    conflict_status      VARCHAR(32)   NULL COMMENT '冲突状态',
    certainty            VARCHAR(16)   NULL COMMENT 'EXPLICIT/INFERRED（AI 候选标记，非核验结论）',
    snapshot_id          BIGINT        NULL COMMENT '点时快照ID',
    version              INT           NOT NULL DEFAULT 1 COMMENT '版本号',
    create_by            BIGINT        NULL COMMENT '创建人ID',
    create_time          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by            BIGINT        NULL COMMENT '修改人ID',
    update_time          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark               VARCHAR(500)  NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_claim_code (claim_code),
    KEY idx_claim_status (verification_status),
    KEY idx_claim_subject (subject_type, subject_ref),
    KEY idx_claim_task (research_task_id),
    KEY idx_claim_thesis (thesis_id),
    CONSTRAINT ck_claim_status CHECK (verification_status IN
        ('PENDING_VERIFICATION','VERIFIED','CONFLICTED','REVISED','INVALIDATED','EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='事实主张表（研究链事实层）';

-- ---------------------------------------------------------------
-- ⑥ quantpf_research_evidence_link：主张↔证据关联
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_evidence_link (
    pk_id             BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    claim_id          BIGINT       NOT NULL COMMENT '事实主张ID（quantpf_research_claim.pk_id）',
    evidence_type     VARCHAR(32)  NOT NULL COMMENT 'PRIMARY_SOURCE/INDEPENDENT_SECONDARY/DERIVED_DATA/AI_EXTRACTED/USER_ANNOTATION',
    event_evidence_id BIGINT       NULL COMMENT '引用研究事件证据表 pk_id',
    material_id       BIGINT       NULL COMMENT '模块一材料ID',
    material_version  VARCHAR(32)  NULL COMMENT '材料版本',
    source_ref        VARCHAR(255) NULL COMMENT '来源引用',
    support_level     VARCHAR(16)  NOT NULL DEFAULT 'SUPPORTS' COMMENT 'SUPPORTS/CONTRADICTS/PARTIAL',
    independence_flag TINYINT      NOT NULL DEFAULT 0 COMMENT '是否独立来源（转载不算独立）',
    create_by         BIGINT       NULL COMMENT '创建人ID',
    create_time       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by         BIGINT       NULL COMMENT '修改人ID',
    update_time       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark            VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    KEY idx_evl_claim (claim_id),
    KEY idx_evl_evidence (event_evidence_id),
    CONSTRAINT fk_evl_claim FOREIGN KEY (claim_id) REFERENCES quantpf_research_claim (pk_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='主张与证据关联表';

-- ---------------------------------------------------------------
-- ⑦ quantpf_research_thesis：解释/研究假设（详设2 §12.1）
-- 传导链数值全部来自 Spring Boot 确定性计算，AI 只组织逻辑与语言
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_thesis (
    pk_id                   BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    thesis_code             VARCHAR(64)  NOT NULL COMMENT '业务编码（雪花发号）',
    research_task_id        BIGINT       NULL COMMENT '研究任务ID',
    draft_id                BIGINT       NULL COMMENT '来源 AI 草稿ID',
    impact_variables        TEXT         NOT NULL COMMENT '影响变量（JSON 数组：name/direction/strength/horizon）',
    transmission_chain      TEXT         NOT NULL COMMENT '传导链（JSON 有序数组，每环含依据/假设/可验证指标）',
    direct_beneficiaries    TEXT         NULL COMMENT '直接受益者（JSON）',
    potential_losers        TEXT         NULL COMMENT '潜在受损者（JSON）',
    reverse_transmission    TEXT         NULL COMMENT '反向传导（JSON）',
    unknown_items           TEXT         NULL COMMENT '关键未知信息（JSON）',
    follow_up_data_required TEXT         NULL COMMENT '需验证的后续数据（JSON）',
    status                  VARCHAR(32)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/ACTIVE/NEEDS_RECALCULATION/INVALIDATED/EXPIRED',
    version                 INT          NOT NULL DEFAULT 1 COMMENT '版本号',
    as_of_time              DATETIME     NOT NULL COMMENT '研究时点',
    create_by               BIGINT       NULL COMMENT '创建人ID',
    create_time             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by               BIGINT       NULL COMMENT '修改人ID',
    update_time             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark                  VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_thesis_code_ver (thesis_code, version),
    KEY idx_thesis_status (status),
    KEY idx_thesis_task (research_task_id),
    CONSTRAINT ck_thesis_status CHECK (status IN ('DRAFT','ACTIVE','NEEDS_RECALCULATION','INVALIDATED','EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究解释/假设表（研究链解释层）';

-- ---------------------------------------------------------------
-- ⑧ quantpf_research_prediction：条件式预测（详设2 §12.2）
-- 概率只引用模块四验证域；样本不足禁止伪精确概率
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_prediction (
    pk_id                     BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    thesis_id                 BIGINT       NOT NULL COMMENT '解释ID（quantpf_research_thesis.pk_id）',
    direction                 VARCHAR(16)  NOT NULL COMMENT 'LONG/SHORT/NEUTRAL（研究方向，非订单方向）',
    forecast_horizon          VARCHAR(32)  NOT NULL COMMENT '预测周期，如 20_TRADING_DAYS/3M/1Y',
    conditions                TEXT         NOT NULL COMMENT '成立条件（JSON）',
    invalidating_conditions   TEXT         NOT NULL COMMENT '失效条件（JSON）',
    expected_path             TEXT         NULL COMMENT '预期路径',
    probability_status        VARCHAR(32)  NOT NULL DEFAULT 'INSUFFICIENT_SAMPLE' COMMENT 'INSUFFICIENT_SAMPLE/PENDING_VALIDATION/VALIDATED',
    sample_result_ref         BIGINT       NULL COMMENT '仅引用模块四验证域结果（本模块不存自算概率）',
    sample_count              INT          NULL COMMENT '样本数（引用验证域）',
    confidence_interval       VARCHAR(64)  NULL COMMENT '置信区间（引用验证域）',
    cost_adjusted_expectation VARCHAR(32)  NULL COMMENT '扣成本期望（引用验证域）',
    max_adverse_excursion     VARCHAR(64)  NULL COMMENT '最大不利波动（引用验证域）',
    data_snapshot_id          BIGINT       NULL COMMENT '点时快照ID',
    rule_version              VARCHAR(32)  NULL COMMENT '规则版本',
    version                   INT          NOT NULL DEFAULT 1 COMMENT '版本号',
    create_by                 BIGINT       NULL COMMENT '创建人ID',
    create_time               DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by                 BIGINT       NULL COMMENT '修改人ID',
    update_time               DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark                    VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    KEY idx_pred_thesis (thesis_id),
    KEY idx_pred_status (probability_status),
    CONSTRAINT fk_pred_thesis FOREIGN KEY (thesis_id) REFERENCES quantpf_research_thesis (pk_id),
    CONSTRAINT ck_pred_prob_status CHECK (probability_status IN ('INSUFFICIENT_SAMPLE','PENDING_VALIDATION','VALIDATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='条件式预测表（研究链预测层）';

-- ---------------------------------------------------------------
-- ⑨ quantpf_research_counter_evidence：反方研究（详设2 §12.3）
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_counter_evidence (
    pk_id           BIGINT        NOT NULL COMMENT '主键（雪花ID）',
    thesis_id       BIGINT        NULL COMMENT '关联解释ID',
    claim_id        BIGINT        NULL COMMENT '关联事实主张ID',
    card_id         BIGINT        NULL COMMENT '关联研究卡ID（三者至少挂一处，应用层校验）',
    counter_type    VARCHAR(32)   NOT NULL COMMENT 'COUNTER_EVIDENCE/UNKNOWN_ITEM/ERROR_LINK/FALSIFICATION_CONDITION/ALTERNATIVE_EXPLANATION/ALTERNATIVE_INSTRUMENT',
    content         VARCHAR(2000) NOT NULL COMMENT '反方内容',
    source_ref      VARCHAR(255)  NULL COMMENT '来源引用',
    agent_run_pk    BIGINT        NULL COMMENT '来自哪次辩论（quantpf_agent_run.pk_id）',
    response_status VARCHAR(32)   NOT NULL DEFAULT 'UNCHECKED' COMMENT 'UNCHECKED/CHECKED/UNCHECKABLE/COUNTER_ESTABLISHED',
    responded_by    BIGINT        NULL COMMENT '响应人ID',
    responded_at    DATETIME      NULL COMMENT '响应时间',
    response_note   VARCHAR(500)  NULL COMMENT '响应说明',
    create_by       BIGINT        NULL COMMENT '创建人ID',
    create_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by       BIGINT        NULL COMMENT '修改人ID',
    update_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark          VARCHAR(500)  NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    KEY idx_ce_thesis (thesis_id),
    KEY idx_ce_card (card_id),
    KEY idx_ce_status (response_status),
    CONSTRAINT ck_ce_response CHECK (response_status IN ('UNCHECKED','CHECKED','UNCHECKABLE','COUNTER_ESTABLISHED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='反方研究表';

-- ---------------------------------------------------------------
-- ⑩ quantpf_screening_run：筛选运行（详设2 §16.4，只增不改）
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_screening_run (
    pk_id            BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    run_code         VARCHAR(64)  NOT NULL COMMENT '运行编码（雪花发号）',
    entry_type       VARCHAR(32)  NOT NULL COMMENT '四入口之一 EVENT_NEWS/STOCK_FUNDAMENTAL/COMMODITY_SUPPLY_DEMAND/PRICE_VOLUME',
    asset_scope      TEXT         NOT NULL COMMENT '范围（市场/行业/品种池 JSON）',
    trigger_source   VARCHAR(32)  NOT NULL COMMENT 'SCHEDULE_WEEKLY/SCHEDULE_DAILY/MANUAL/EVENT/REVALIDATION',
    rule_version     VARCHAR(32)  NOT NULL COMMENT '规则版本',
    score_version    VARCHAR(32)  NOT NULL COMMENT '评分版本',
    feature_version  VARCHAR(32)  NULL COMMENT '特征版本',
    data_snapshot_id BIGINT       NOT NULL COMMENT '数据快照ID（时点冻结）',
    as_of_time       DATETIME     NOT NULL COMMENT '筛选时点',
    candidate_count  INT          NULL COMMENT '入选数',
    reject_count     INT          NULL COMMENT '淘汰数',
    defer_count      INT          NULL COMMENT '暂缓数',
    status           VARCHAR(32)  NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/COMPLETED/FAILED/CANCELLED',
    started_at       DATETIME     NULL COMMENT '开始时间',
    finished_at      DATETIME     NULL COMMENT '结束时间',
    create_by        BIGINT       NULL COMMENT '创建人ID',
    create_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by        BIGINT       NULL COMMENT '修改人ID',
    update_time      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark           VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_screening_run_code (run_code),
    KEY idx_screening_entry_time (entry_type, as_of_time),
    CONSTRAINT ck_screening_status CHECK (status IN ('RUNNING','COMPLETED','FAILED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='筛选运行记录表（只增不改）';

-- ---------------------------------------------------------------
-- ⑪ quantpf_candidate_assessment：候选评估（详设2 §15/16）
-- research_score ≤ 70（模块二研究分，不得当总分）
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_candidate_assessment (
    pk_id                       BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    screening_run_id            BIGINT       NOT NULL COMMENT '筛选运行ID（quantpf_screening_run.pk_id）',
    subject_type                VARCHAR(32)  NOT NULL COMMENT '主体类型',
    subject_ref                 BIGINT       NOT NULL COMMENT '主体引用',
    instrument_id               BIGINT       NULL COMMENT '模块一标的身份ID；未解析时 NULL 且 reason_code=SUBJECT_UNRESOLVED',
    stage                       VARCHAR(32)  NOT NULL COMMENT 'RESEARCH_LEAD/RESEARCH_CANDIDATE/VERIFIED_RESEARCH_CANDIDATE/RESEARCH_CARD_READY/RESEARCH_READY',
    result_type                 VARCHAR(32)  NOT NULL COMMENT 'PASS/REJECT/DEFER/OPPORTUNITY_PASSED/NO_MATCH/INVALIDATED/EXPIRED',
    reason_code                 VARCHAR(64)  NULL COMMENT '淘汰/暂缓原因码（详设2 §16.3 字典）',
    hard_gate_results           TEXT         NOT NULL COMMENT '9 项硬门禁逐项结果（JSON：gate/passed/evidenceRef）',
    research_score              DECIMAL(5,1) NULL COMMENT '模块二研究分（四维合计满分70）',
    dimension_scores            TEXT         NULL COMMENT '四维分项 JSON（事件15/传导20/质量20/估值15）',
    dimension_evidence_refs     TEXT         NULL COMMENT '分项证据引用（JSON）',
    penalties                   TEXT         NULL COMMENT '扣分项（JSON）',
    unknown_or_missing_dimensions TEXT       NULL COMMENT '缺失维度（不得默认满分/中性）',
    rank_within_run             INT          NULL COMMENT '本次运行内排名',
    score_explanation           TEXT         NULL COMMENT '评分解释',
    snapshot_id                 BIGINT       NULL COMMENT '数据快照ID',
    quant_feature_snapshot_id   BIGINT       NULL COMMENT '量价特征快照ID',
    rule_version                VARCHAR(32)  NULL COMMENT '规则版本',
    valid_until                 DATETIME     NULL COMMENT '有效期',
    create_by                   BIGINT       NULL COMMENT '创建人ID',
    create_time                 DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by                   BIGINT       NULL COMMENT '修改人ID',
    update_time                 DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark                      VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    KEY idx_ca_run (screening_run_id, rank_within_run),
    KEY idx_ca_subject (subject_type, subject_ref),
    KEY idx_ca_result (result_type, reason_code),
    CONSTRAINT fk_ca_run FOREIGN KEY (screening_run_id) REFERENCES quantpf_screening_run (pk_id),
    CONSTRAINT ck_ca_result CHECK (result_type IN ('PASS','REJECT','DEFER','OPPORTUNITY_PASSED','NO_MATCH','INVALIDATED','EXPIRED')),
    CONSTRAINT ck_ca_score CHECK (research_score IS NULL OR research_score <= 70)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='候选评估表';

-- ---------------------------------------------------------------
-- ⑫ quantpf_research_card：研究决策卡（详设2 §17，版本化只增不改）
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_card (
    pk_id                                BIGINT        NOT NULL COMMENT '主键（雪花ID）',
    card_code                            VARCHAR(64)   NOT NULL COMMENT '卡片编码（雪花发号，版本链共享）',
    card_version                         INT           NOT NULL DEFAULT 1 COMMENT '卡片版本（只增不改）',
    previous_card_id                     BIGINT        NULL COMMENT '上一版本 pk_id',
    assessment_id                        BIGINT        NOT NULL COMMENT '候选评估ID',
    research_task_id                     BIGINT        NULL COMMENT '研究任务ID',
    thesis_id                            BIGINT        NULL COMMENT '解释ID',
    prediction_id                        BIGINT        NULL COMMENT '预测ID',
    asset_type                           VARCHAR(16)   NOT NULL COMMENT 'STOCK/FUTURES/SPOT',
    subject_ref                          BIGINT        NOT NULL COMMENT '主体引用',
    instrument_ref                       BIGINT        NULL COMMENT '模块一标的身份ID',
    direction                            VARCHAR(16)   NULL COMMENT 'LONG/SHORT/NEUTRAL',
    research_period                      VARCHAR(16)   NULL COMMENT 'SHORT/MEDIUM/LONG',
    research_conclusion                  VARCHAR(2000) NOT NULL COMMENT '普通语言结论（第一层展示）',
    research_status                      VARCHAR(32)   NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PENDING_REVIEW/APPROVED/REJECTED/DEFERRED/EXPIRED/INVALIDATED',
    message_validity                     VARCHAR(48)   NULL COMMENT '消息有效性（V5 §5.4.1 七态）',
    price_reaction_status                VARCHAR(32)   NULL COMMENT '价格反应状态',
    opportunity_status                   VARCHAR(32)   NOT NULL COMMENT '机会状态（详设2 §17.2 九态）',
    fact_refs                            TEXT          NULL COMMENT '事实引用（JSON，指向 claim pk）',
    event_refs                           TEXT          NULL COMMENT '事件引用（JSON）',
    citation_refs                        TEXT          NULL COMMENT '引用清单（JSON，指向 evidence pk）',
    market_expectation                   TEXT          NULL COMMENT '市场原有预期',
    new_information                      TEXT          NULL COMMENT '新增信息',
    fundamental_or_supply_demand_analysis TEXT         NULL COMMENT '基本面/供需分析',
    valuation_basis_term_analysis        TEXT          NULL COMMENT '估值/预期差 或 基差/期限结构分析',
    support_evidence_refs                TEXT          NULL COMMENT '支持证据引用（JSON）',
    counter_evidence_refs                TEXT          NULL COMMENT '反方证据引用（JSON）',
    unknown_items                        TEXT          NULL COMMENT '未知项（JSON）',
    falsification_conditions             TEXT          NULL COMMENT '证伪条件（JSON）',
    market_state                         VARCHAR(32)   NULL COMMENT '市场状态',
    price_position                       VARCHAR(32)   NULL COMMENT '价格位置',
    volume_state                         VARCHAR(32)   NULL COMMENT '量价状态（模块一特征）',
    open_interest_state                  VARCHAR(32)   NULL COMMENT '持仓量状态',
    quant_feature_snapshot_ref           BIGINT        NULL COMMENT '量价特征快照ID',
    price_supports_thesis                VARCHAR(16)   NULL COMMENT 'SUPPORTS/CONFLICTS/NEUTRAL/INSUFFICIENT',
    sample_result_ref                    BIGINT        NULL COMMENT '概率只引用模块四验证域',
    probability_status                   VARCHAR(32)   NULL COMMENT 'INSUFFICIENT_SAMPLE/PENDING_VALIDATION/VALIDATED',
    satisfied_conditions                 TEXT          NULL COMMENT '已满足条件（JSON）',
    unsatisfied_conditions               TEXT          NULL COMMENT '未满足条件（JSON）',
    next_check_conditions                TEXT          NULL COMMENT '下一步检查条件（JSON）',
    strategy_evaluation_hints            TEXT          NULL COMMENT '给模块三的策略评估提示（非策略结论）',
    short_term_expectation               TEXT          NULL COMMENT '短期（约2周）条件式预期',
    medium_term_expectation              TEXT          NULL COMMENT '中期（约3个月~1年）条件式预期',
    long_term_expectation                TEXT          NULL COMMENT '长期（约半年~3年）条件式预期',
    handoff_status                       VARCHAR(32)   NOT NULL DEFAULT 'NONE' COMMENT '交接状态冗余（权威在 handoff 表）',
    as_of_time                           DATETIME      NOT NULL COMMENT '研究时点',
    valid_until                          DATETIME      NOT NULL COMMENT '有效期',
    expiry_action                        VARCHAR(32)   NULL COMMENT '到期动作 EXPIRE/RECHECK',
    data_snapshot_id                     BIGINT        NULL COMMENT '数据快照ID',
    rule_version                         VARCHAR(32)   NULL COMMENT '规则版本',
    workflow_version                     VARCHAR(32)   NULL COMMENT 'Workflow 版本',
    prompt_version                       VARCHAR(32)   NULL COMMENT 'Prompt 版本',
    ai_explanation_draft                 MEDIUMTEXT    NULL COMMENT 'Dify/TA 生成的说明草稿（展示层，标注 AI草稿）',
    create_by                            BIGINT        NULL COMMENT '创建人ID',
    create_time                          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by                            BIGINT        NULL COMMENT '修改人ID',
    update_time                          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark                               VARCHAR(500)  NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_card_code_ver (card_code, card_version),
    KEY idx_card_status (research_status, valid_until),
    KEY idx_card_subject (asset_type, subject_ref),
    KEY idx_card_opportunity (opportunity_status),
    CONSTRAINT ck_card_status CHECK (research_status IN
        ('DRAFT','PENDING_REVIEW','APPROVED','REJECTED','DEFERRED','EXPIRED','INVALIDATED')),
    CONSTRAINT ck_card_opportunity CHECK (opportunity_status IN
        ('ACTIONABLE_FOR_RESEARCH','WAIT_PULLBACK','WAIT_BREAKOUT','OPPORTUNITY_PASSED','OBSERVE_ONLY',
         'BLOCKED','DATA_INSUFFICIENT','INVALIDATED','NO_OPPORTUNITY'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究决策卡表（版本化只增不改）';

-- ---------------------------------------------------------------
-- ⑬ quantpf_research_review：人工审核/覆盖记录（详设2 §18.2）
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_review (
    pk_id           BIGINT        NOT NULL COMMENT '主键（雪花ID）',
    target_type     VARCHAR(32)   NOT NULL COMMENT 'CARD/CLAIM/THESIS/HANDOFF/CANDIDATE/BRIEF',
    target_id       BIGINT        NOT NULL COMMENT '审核对象 pk_id',
    target_version  INT           NOT NULL COMMENT '审核时对象版本（乐观锁比对，不一致 409）',
    review_action   VARCHAR(16)   NOT NULL COMMENT 'CONFIRM/REJECT/DEFER/REQUEST_MORE/OVERRIDE/EXPIRE',
    reason          VARCHAR(1000) NOT NULL COMMENT '理由必填（V5 §14.6 留痕）',
    override_fields TEXT          NULL COMMENT 'OVERRIDE 时作用字段+前后值（JSON）',
    override_expiry DATETIME      NULL COMMENT '覆盖有效期',
    defer_until     DATETIME      NULL COMMENT '暂缓至',
    defer_condition VARCHAR(500)  NULL COMMENT '暂缓复核条件',
    reviewer_id     BIGINT        NOT NULL COMMENT '审核人ID',
    reviewed_at     DATETIME      NOT NULL COMMENT '审核时间',
    create_by       BIGINT        NULL COMMENT '创建人ID',
    create_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by       BIGINT        NULL COMMENT '修改人ID',
    update_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark          VARCHAR(500)  NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    KEY idx_review_target (target_type, target_id, reviewed_at),
    KEY idx_review_reviewer (reviewer_id, reviewed_at),
    CONSTRAINT ck_review_action CHECK (review_action IN ('CONFIRM','REJECT','DEFER','REQUEST_MORE','OVERRIDE','EXPIRE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究人工审核/覆盖记录表';

-- ---------------------------------------------------------------
-- ⑭ quantpf_candidate_handoff：候选交接（详设2 §18.3/18.4）
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_candidate_handoff (
    pk_id           BIGINT        NOT NULL COMMENT '主键（雪花ID）',
    handoff_code    VARCHAR(64)   NOT NULL COMMENT '交接编码（雪花发号）',
    card_id         BIGINT        NOT NULL COMMENT '研究卡 pk_id',
    card_version    INT           NOT NULL COMMENT '研究卡版本',
    candidate_id    BIGINT        NOT NULL COMMENT '候选评估 pk_id',
    direction       VARCHAR(16)   NULL COMMENT 'LONG/SHORT/NEUTRAL',
    research_period VARCHAR(16)   NULL COMMENT 'SHORT/MEDIUM/LONG',
    opportunity_status VARCHAR(32) NULL COMMENT '机会状态快照',
    research_score  DECIMAL(5,1)  NULL COMMENT '研究分快照',
    payload_refs    TEXT          NOT NULL COMMENT '事实/反方/条件/快照引用清单（JSON，只传引用不复制内容）',
    status          VARCHAR(32)   NOT NULL DEFAULT 'HANDOFF_PENDING' COMMENT '交接状态（详设2 §18.4 六态）',
    idempotency_key VARCHAR(128)  NOT NULL COMMENT '幂等键（重复交接返回原回执）',
    correlation_id  VARCHAR(64)   NULL COMMENT '关联ID',
    causation_id    VARCHAR(64)   NULL COMMENT '因果ID',
    reject_reason   VARCHAR(500)  NULL COMMENT '拒绝原因',
    receipt_at      DATETIME      NULL COMMENT '模块三回执时间',
    valid_until     DATETIME      NULL COMMENT '交接有效期',
    event_published TINYINT       NOT NULL DEFAULT 0 COMMENT 'ResearchCandidateReadyEvent 已发布标记',
    create_by       BIGINT        NULL COMMENT '创建人ID',
    create_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by       BIGINT        NULL COMMENT '修改人ID',
    update_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark          VARCHAR(500)  NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_handoff_idem (idempotency_key),
    UNIQUE KEY uk_handoff_code (handoff_code),
    KEY idx_handoff_card (card_id),
    KEY idx_handoff_status (status),
    CONSTRAINT ck_handoff_status CHECK (status IN
        ('HANDOFF_PENDING','HANDOFF_VALIDATING','HANDED_OFF','HANDOFF_REJECTED','HANDOFF_EXPIRED','HANDOFF_INVALIDATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究候选交接表（模块二→模块三）';

-- ---------------------------------------------------------------
-- ⑮ quantpf_research_qa_log：问答审计（详设2 §20.1）；高频日志表不建 FK
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_qa_log (
    pk_id                 BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    conversation_id       VARCHAR(64)  NOT NULL COMMENT '会话ID（多轮追问）',
    question              TEXT         NOT NULL COMMENT '用户问题',
    intent_type           VARCHAR(32)  NULL COMMENT '意图类型（V5 §14.2 五类问答）',
    asset_type            VARCHAR(16)  NULL COMMENT '资产类型',
    subject_ref           BIGINT       NULL COMMENT '主体引用',
    research_period       VARCHAR(16)  NULL COMMENT '研究周期',
    query_refs            TEXT         NULL COMMENT 'Spring Boot 实际执行的结构化查询与结果引用（JSON）',
    invocation_id         BIGINT       NULL COMMENT '关联 Dify 调用 pk_id',
    answer_draft          MEDIUMTEXT   NULL COMMENT 'Dify 组织的回答草稿（含证据引用）',
    answer_final          MEDIUMTEXT   NULL COMMENT '引用校验通过后的最终展示内容',
    citation_check_status VARCHAR(32)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PASSED/FAILED（FAILED 降级为待补充）',
    answered_at           DATETIME     NULL COMMENT '回答时间',
    user_id               BIGINT       NOT NULL COMMENT '提问用户ID',
    create_by             BIGINT       NULL COMMENT '创建人ID',
    create_time           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by             BIGINT       NULL COMMENT '修改人ID',
    update_time           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark                VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    KEY idx_qa_conv (conversation_id),
    KEY idx_qa_user_time (user_id, create_time),
    CONSTRAINT ck_qa_citation CHECK (citation_check_status IN ('PENDING','PASSED','FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究问答审计表';

-- ---------------------------------------------------------------
-- ⑯ quantpf_research_notify_record：通知发送记录（决策 J3）；高频日志表不建 FK
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_notify_record (
    pk_id           BIGINT        NOT NULL COMMENT '主键（雪花ID）',
    biz_type        VARCHAR(32)   NOT NULL COMMENT 'TASK_COMPLETED/REVIEW_PENDING/HANDOFF_REJECTED/BRIEF_PUBLISHED/FACT_REVISED/CARD_EXPIRING',
    biz_id          BIGINT        NOT NULL COMMENT '业务对象 pk（task/card/handoff/brief…）',
    channel         VARCHAR(16)   NOT NULL COMMENT 'SSE/EMAIL',
    receiver_id     BIGINT        NOT NULL COMMENT '接收人（sys_user.user_id）',
    title           VARCHAR(255)  NOT NULL COMMENT '通知标题',
    content_summary VARCHAR(1000) NULL COMMENT '内容摘要（脱敏）',
    content_ref     VARCHAR(255)  NULL COMMENT '跳转路由或消息ID',
    send_status     VARCHAR(16)   NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SENT/FAILED/SKIPPED',
    error_message   VARCHAR(500)  NULL COMMENT '失败原因',
    sent_at         DATETIME      NULL COMMENT '发送时间',
    create_by       BIGINT        NULL COMMENT '创建人ID',
    create_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by       BIGINT        NULL COMMENT '修改人ID',
    update_time     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark          VARCHAR(500)  NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    KEY idx_notify_biz (biz_type, biz_id),
    KEY idx_notify_receiver (receiver_id, send_status, create_time),
    CONSTRAINT ck_notify_status CHECK (send_status IN ('PENDING','SENT','FAILED','SKIPPED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究通知发送记录表';

-- ---------------------------------------------------------------
-- ⑰ quantpf_research_news_brief：每日速递（决策 J5）
-- news_code 19位：前10位 yyyyMMddHH（收录时刻）+ 后9位当日序号（Redis 发号，DB 降级）
-- AI 不得自创参考链接：链接必须来自材料表已采集原文 URL
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS quantpf_research_news_brief (
    pk_id                BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    news_code            CHAR(19)     NOT NULL COMMENT '新闻编码：yyyyMMddHH(10位)+当日序号(9位零填充)',
    brief_date           DATE         NOT NULL COMMENT '速递日期',
    category             VARCHAR(32)  NOT NULL COMMENT '分类 MACRO/POLICY/INDUSTRY/COMPANY/COMMODITY/MARKET/OTHER',
    title                VARCHAR(255) NOT NULL COMMENT '标题',
    summary              TEXT         NOT NULL COMMENT '内容概览',
    background           TEXT         NULL COMMENT '背景',
    user_impact          TEXT         NULL COMMENT '对使用者的影响',
    community_discussion TEXT         NULL COMMENT '社区讨论（D级来源线索：仅观点/情绪，非事实）',
    insight              TEXT         NULL COMMENT '启示',
    reference_links      TEXT         NULL COMMENT '参考链接（JSON 数组：[{title,url,sourceLevel,publishedAt}]）',
    tags                 VARCHAR(500) NULL COMMENT '标签（逗号分隔）',
    source_id            BIGINT       NULL COMMENT '来源ID（模块一 quantpf_data_source）',
    source_ref           VARCHAR(255) NULL COMMENT '来源引用/原文链接',
    material_id          BIGINT       NULL COMMENT '关联原始材料ID',
    research_event_id    BIGINT       NULL COMMENT '关联研究事件ID（有则挂事件链）',
    draft_id             BIGINT       NULL COMMENT '生成该速递的 AI 草稿ID',
    generation_type      VARCHAR(16)  NOT NULL DEFAULT 'AI' COMMENT 'AI/RULE/MANUAL',
    validation_status    VARCHAR(32)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PASSED/FAILED（引用/授权/时间校验）',
    publish_status       VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PUBLISHED/WITHDRAWN',
    published_at         DATETIME     NULL COMMENT '发布时间',
    create_by            BIGINT       NULL COMMENT '创建人ID',
    create_time          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_by            BIGINT       NULL COMMENT '修改人ID',
    update_time          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    remark               VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_news_code (news_code),
    KEY idx_brief_date_cat (brief_date, category, publish_status),
    KEY idx_brief_event (research_event_id),
    KEY idx_brief_publish (publish_status, brief_date),
    CONSTRAINT ck_brief_validation CHECK (validation_status IN ('PENDING','PASSED','FAILED')),
    CONSTRAINT ck_brief_publish CHECK (publish_status IN ('DRAFT','PUBLISHED','WITHDRAWN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='每日速递表（新闻分析研究解释结构化结果）';
