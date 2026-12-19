-- =====================================================================
-- V1_59_0  巨潮单源公告试点（设计 2026-12-13 §5）
-- 目的：① 为来源公告提供稳定外部身份与原子去重；② 承载四项用途许可（默认拒绝）。
-- 兼容：仅追加结构与空表，不回填历史、不开启任何权限、不植入菜单。
-- 执行：MySQL 8.0.20+；先由 DBA 在测试库重放，再按部署顺序上线。
-- 注意：本脚本不授权任何数据用途；许可行须由已授权运维按审批证据单独写入。
-- =====================================================================

-- 1) 来源公告外部身份：同来源 + 同公告 ID 唯一；旧人工消息保持 NULL 不受影响
ALTER TABLE quantpf_research_message
    ADD COLUMN source_external_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '来源公告稳定外部ID（如巨潮 announcementId）；人工消息为 NULL' AFTER msg_code,
    ADD UNIQUE KEY uk_rm_source_external (source_id, source_external_id),
    ADD CONSTRAINT ck_rm_source_external CHECK (
        source_external_id IS NULL
        OR (CHAR_LENGTH(TRIM(source_external_id)) BETWEEN 1 AND 128 AND origin_type = 'SOURCE')
    );

-- 2) 来源用途策略：四用途独立，行缺失/关闭/过期一律拒绝
CREATE TABLE quantpf_research_message_source_policy (
    pk_id            BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    source_id        BIGINT       NOT NULL COMMENT '来源数据源ID（quantpf_data_source.pk_id）',
    endpoint_name    VARCHAR(64)  NOT NULL COMMENT '来源接口名（如 hisAnnouncement）',
    fetch_allowed    TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '自动获取许可（1允许/0拒绝）',
    store_allowed    TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '保存许可（1允许/0拒绝）',
    display_allowed  TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '站内展示许可（1允许/0拒绝）',
    research_allowed TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '外部模型研究许可（1允许/0拒绝）',
    store_days       INT          NOT NULL DEFAULT 0 COMMENT '留存天数；0 表示不自动到期',
    field_scope      VARCHAR(1000) NULL COMMENT '获准字段清单（逗号分隔），空表示仅标题/时间/来源/链接',
    audience_scope   VARCHAR(200) NULL COMMENT '展示受众范围说明（团队/部门），空表示未限定但需登录',
    model_recipient  VARCHAR(200) NULL COMMENT '允许的接收方（如 dify-ta 环境标识）',
    expires_at       DATETIME(3)  NULL COMMENT '策略到期时间（UTC）；NULL 表示不按时间到期',
    closed           TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '0生效/1作废（新版本替代时置1）',
    policy_version   VARCHAR(32)  NOT NULL COMMENT '策略版本（递增，写入后不改）',
    evidence_ref     VARCHAR(500) NOT NULL COMMENT '许可证据引用（合同/邮件/审批单编号，不存原文）',
    reviewed_by      BIGINT       NOT NULL COMMENT '审批人 sys_user.user_id（写入来源版本时作为 published_by）',
    remark           VARCHAR(500) NULL COMMENT '备注',
    create_by        BIGINT       NULL COMMENT '创建人ID',
    create_time      DATETIME(3)  NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_by        BIGINT       NULL COMMENT '修改人ID',
    update_time      DATETIME(3)  NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '修改时间（UTC）',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rmsp_source_endpoint_version (source_id, endpoint_name, policy_version),
    KEY idx_rmsp_source_active (source_id, closed, expires_at),
    CONSTRAINT fk_rmsp_source FOREIGN KEY (source_id) REFERENCES quantpf_data_source (pk_id),
    CONSTRAINT fk_rmsp_reviewer FOREIGN KEY (reviewed_by) REFERENCES sys_user (user_id),
    CONSTRAINT ck_rmsp_flags CHECK (fetch_allowed IN (0,1) AND store_allowed IN (0,1)
        AND display_allowed IN (0,1) AND research_allowed IN (0,1) AND closed IN (0,1)),
    CONSTRAINT ck_rmsp_store_days CHECK (store_days >= 0),
    CONSTRAINT ck_rmsp_evidence CHECK (CHAR_LENGTH(TRIM(evidence_ref)) BETWEEN 1 AND 500),
    CONSTRAINT ck_rmsp_version CHECK (CHAR_LENGTH(TRIM(policy_version)) BETWEEN 1 AND 32)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='来源消息四项用途许可（默认拒绝；缺失行即不放行）';

-- 3) 采集按来源查重与按可得时间读取的辅助索引（试点量小，仅必要索引）
ALTER TABLE quantpf_research_message ADD KEY idx_rm_origin_status (origin_type, status, available_at, pk_id);
