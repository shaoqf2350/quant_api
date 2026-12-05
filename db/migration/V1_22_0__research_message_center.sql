-- =====================================================================
-- 消息中心权威字段基线；MySQL 8.0.20+，仅新增结构，不迁移旧速递/不回填/不植入菜单。
-- 所有 DATETIME(3) 均为 UTC；DEFAULT 使用 UTC_TIMESTAMP(3)，应用显式写入 UTC 修改时间。
-- 主键由应用雪花发号；所有 FK 默认 RESTRICT/NO ACTION，不允许级联物理删除。
-- 版本及发布引用只增不改（含审计字段）；需以数据库账号权限及服务事务保证，不以触发器伪装实现。
-- 发布事务：锁主表并校验 row_version -> 新建完整 version + ref -> 更新发布指针及状态。
-- 对外读取 published_version_no 对应 full_payload/ref，不读可能已修改的当前草稿元数据/detail。
-- 改版须先回 DRAFT、递增 content_version；旧发布指针保留。WITHDRAWN/逻辑删除禁止新研究引用。
-- AI 仅可创建草稿；PASSED 不等于人工发布授权，发布必须校验人工操作者及材料授权/时效。
-- =====================================================================

CREATE TABLE quantpf_research_message (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    msg_code CHAR(19) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '全消息域唯一：Asia/Shanghai yyyyMMddHHmm加7位分钟序号；非消息时间',
    msg_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '一级类型稳定英文编码',
    sub_type VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '17种二级类型稳定英文编码；未知可空',
    title VARCHAR(500) NOT NULL COMMENT '消息标题',
    summary VARCHAR(2000) NULL COMMENT '内容概览',
    region_scope VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DOMESTIC' COMMENT 'LOCAL/DOMESTIC/INTERNATIONAL/REGIONAL；默认国内',
    country_code CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT 'CN' COMMENT '国家ISO 3166-1 alpha-2；国际全球范围须显式写NULL',
    admin_region_code VARCHAR(64) NULL COMMENT '地方行政区标准代码；格式由国家字典校验',
    locality_name VARCHAR(255) NULL COMMENT 'LOCAL本地具体地区；冻结时不能动态按当前位置解释',
    event_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'BREAKING/WARNING/RUMOR_REFUTAL；非事件可空',
    msg_time DATETIME(3) NOT NULL COMMENT '消息原始发生/发布时间（UTC）',
    display_timezone VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'Asia/Shanghai' COMMENT 'IANA显示时区；数据库时间仍统一UTC',
    available_at DATETIME(3) NOT NULL COMMENT '本系统首次合法可得时间（UTC），非录入时间替代值',
    source_id BIGINT NULL COMMENT '来源数据源ID',
    raw_snapshot_id BIGINT NULL COMMENT '原始材料快照ID；与来源一致性由发布事务校验',
    authorization_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/AUTHORIZED/UNAUTHORIZED/EXPIRED',
    quality_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING_REVIEW' COMMENT 'AVAILABLE/PARTIAL/CONFLICTED/STALE/INVALID/PENDING_REVIEW',
    origin_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'SOURCE/MANUAL/AI',
    validation_state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PASSED/NEEDS_REVIEW/REJECTED',
    authenticity_score DECIMAL(5,2) NULL COMMENT '真实性评估0至100；非收益概率，不伪造缺失评分',
    authenticity_basis TEXT NULL COMMENT '真实性评分依据及证据引用说明',
    authenticity_method VARCHAR(64) NULL COMMENT '真实性评分规则/人工方法及版本',
    authenticity_reviewer_id BIGINT NULL COMMENT '真实性评估复核人ID',
    authenticity_reviewed_at DATETIME(3) NULL COMMENT '真实性评估复核时间（UTC）',
    beneficiary_summary VARCHAR(2000) NULL COMMENT '受益对象摘要；结构化依据在版本引用',
    loser_summary VARCHAR(2000) NULL COMMENT '受损对象摘要；结构化依据在版本引用',
    source_url VARCHAR(2048) NULL COMMENT '已采集原文URL；禁止AI自造',
    ref_url VARCHAR(2048) NULL COMMENT '首选参考URL；完整引用保存在版本引用表',
    primary_oss_id BIGINT NULL COMMENT '主附件sys_oss.oss_id；下载仍校验授权',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PUBLISHED/WITHDRAWN',
    content_version INT NOT NULL DEFAULT 1 COMMENT '当前工作内容版本号；每次新发布大于历史发布版本',
    published_version_no INT NULL COMMENT '最后已发布版本独立指针；草稿改版不清除旧指针',
    row_version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
    del_flag TINYINT NOT NULL DEFAULT 0 COMMENT '0正常/1逻辑删除',
    deleted_by BIGINT NULL COMMENT '逻辑删除操作者',
    deleted_at DATETIME(3) NULL COMMENT '逻辑删除时间（UTC）',
    delete_reason VARCHAR(500) NULL COMMENT '逻辑删除原因',
    withdrawn_by BIGINT NULL COMMENT '最近撤回操作者',
    withdrawn_at DATETIME(3) NULL COMMENT '最近撤回时间（UTC）',
    withdraw_reason VARCHAR(500) NULL COMMENT '最近撤回原因；重新发布仍保留审计',
    create_by BIGINT NULL COMMENT '创建人ID',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_by BIGINT NULL COMMENT '修改人ID',
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '修改时间（UTC，应用显式维护）',
    remark VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rm_message_code_global (msg_code),
    KEY idx_rm_list (del_flag, status, msg_type, msg_time, pk_id),
    KEY idx_rm_region (region_scope, country_code, admin_region_code, msg_time),
    KEY idx_rm_available (available_at, pk_id),
    KEY idx_rm_source (source_id, raw_snapshot_id),
    CONSTRAINT fk_rm_source FOREIGN KEY (source_id) REFERENCES quantpf_data_source (pk_id),
    CONSTRAINT fk_rm_raw FOREIGN KEY (raw_snapshot_id) REFERENCES quantpf_data_raw_snapshot (pk_id),
    CONSTRAINT fk_rm_oss FOREIGN KEY (primary_oss_id) REFERENCES sys_oss (oss_id),
    CONSTRAINT ck_rm_code CHECK (REGEXP_LIKE(msg_code, '^[0-9]{19}$', 'c')),
    CONSTRAINT ck_rm_title CHECK (CHAR_LENGTH(TRIM(title)) BETWEEN 1 AND 500),
    CONSTRAINT ck_rm_type CHECK (msg_type IN ('news','announcements','research','macro','sentiment','industry','methodology')),
    CONSTRAINT ck_rm_sub_type CHECK (sub_type IN (
        'POLITICS','FINANCE','TECHNOLOGY','AGRICULTURE','SOCIETY','LAW',
        'ENTERTAINMENT','SPORTS','DEFENSE','INTERNATIONAL','EDUCATION_SCIENCE',
        'HEALTH','ENERGY_ENVIRONMENT','TRANSPORT_INFRA','REAL_ESTATE','AUTOMOTIVE','OTHER'
    )),
    CONSTRAINT ck_rm_region CHECK (
        (region_scope = 'DOMESTIC' AND country_code IS NOT NULL AND country_code = 'CN' AND admin_region_code IS NULL AND locality_name IS NULL) OR
        (region_scope = 'INTERNATIONAL' AND (country_code IS NULL OR REGEXP_LIKE(country_code, '^[A-Z]{2}$', 'c')) AND admin_region_code IS NULL AND locality_name IS NULL) OR
        (region_scope = 'REGIONAL' AND country_code IS NOT NULL AND REGEXP_LIKE(country_code, '^[A-Z]{2}$', 'c') AND admin_region_code IS NOT NULL AND CHAR_LENGTH(TRIM(admin_region_code)) BETWEEN 1 AND 64 AND locality_name IS NULL) OR
        (region_scope = 'LOCAL' AND country_code IS NOT NULL AND REGEXP_LIKE(country_code, '^[A-Z]{2}$', 'c') AND locality_name IS NOT NULL AND CHAR_LENGTH(TRIM(locality_name)) BETWEEN 1 AND 255 AND (admin_region_code IS NULL OR CHAR_LENGTH(TRIM(admin_region_code)) BETWEEN 1 AND 64))
    ),
    CONSTRAINT ck_rm_event CHECK (event_type IS NULL OR event_type IN ('BREAKING','WARNING','RUMOR_REFUTAL')),
    CONSTRAINT ck_rm_timezone CHECK (CHAR_LENGTH(TRIM(display_timezone)) BETWEEN 1 AND 64),
    CONSTRAINT ck_rm_auth CHECK (authorization_status IN ('PENDING','AUTHORIZED','UNAUTHORIZED','EXPIRED')),
    CONSTRAINT ck_rm_quality CHECK (quality_status IN ('AVAILABLE','PARTIAL','CONFLICTED','STALE','INVALID','PENDING_REVIEW')),
    CONSTRAINT ck_rm_origin CHECK (origin_type IN ('SOURCE','MANUAL','AI')),
    CONSTRAINT ck_rm_source_origin CHECK (origin_type <> 'SOURCE' OR (source_id IS NOT NULL AND raw_snapshot_id IS NOT NULL)),
    CONSTRAINT ck_rm_validation CHECK (validation_state IN ('PENDING','PASSED','NEEDS_REVIEW','REJECTED')),
    CONSTRAINT ck_rm_authenticity CHECK (
        (authenticity_score IS NULL AND authenticity_basis IS NULL AND authenticity_method IS NULL AND authenticity_reviewer_id IS NULL AND authenticity_reviewed_at IS NULL) OR
        (authenticity_score IS NOT NULL AND authenticity_score BETWEEN 0 AND 100 AND authenticity_basis IS NOT NULL AND CHAR_LENGTH(TRIM(authenticity_basis)) > 0 AND authenticity_method IS NOT NULL AND CHAR_LENGTH(TRIM(authenticity_method)) > 0 AND authenticity_reviewer_id IS NOT NULL AND authenticity_reviewed_at IS NOT NULL)
    ),
    CONSTRAINT ck_rm_urls CHECK ((source_url IS NULL OR CHAR_LENGTH(TRIM(source_url)) BETWEEN 1 AND 2048) AND (ref_url IS NULL OR CHAR_LENGTH(TRIM(ref_url)) BETWEEN 1 AND 2048)),
    CONSTRAINT ck_rm_status CHECK (status IN ('DRAFT','PUBLISHED','WITHDRAWN')),
    CONSTRAINT ck_rm_versions CHECK (content_version >= 1 AND row_version >= 0 AND (published_version_no IS NULL OR (published_version_no >= 1 AND published_version_no <= content_version))),
    CONSTRAINT ck_rm_published CHECK (status <> 'PUBLISHED' OR (published_version_no IS NOT NULL AND published_version_no = content_version AND authorization_status = 'AUTHORIZED' AND validation_state = 'PASSED')),
    CONSTRAINT ck_rm_delete CHECK ((del_flag = 0 AND deleted_by IS NULL AND deleted_at IS NULL AND delete_reason IS NULL) OR (del_flag = 1 AND deleted_by IS NOT NULL AND deleted_at IS NOT NULL AND delete_reason IS NOT NULL AND CHAR_LENGTH(TRIM(delete_reason)) > 0)),
    CONSTRAINT ck_rm_withdraw_audit CHECK ((withdrawn_by IS NULL AND withdrawn_at IS NULL AND withdraw_reason IS NULL) OR (withdrawn_by IS NOT NULL AND withdrawn_at IS NOT NULL AND withdraw_reason IS NOT NULL AND CHAR_LENGTH(TRIM(withdraw_reason)) > 0)),
    CONSTRAINT ck_rm_withdrawn CHECK (status <> 'WITHDRAWN' OR (published_version_no IS NOT NULL AND withdrawn_by IS NOT NULL AND withdrawn_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究消息当前轻量元数据及独立发布指针';

CREATE TABLE quantpf_research_message_detail (
    message_pk_id BIGINT NOT NULL COMMENT '主键且关联消息ID；与消息一对一，不另造雪花ID',
    content MEDIUMTEXT NULL COMMENT '当前正文；草稿允许暂缺，发布要求服务校验',
    background MEDIUMTEXT NULL COMMENT '背景',
    influence MEDIUMTEXT NULL COMMENT '影响分析（非订单/仓位指令）',
    community_discussion MEDIUMTEXT NULL COMMENT '社区讨论仅观点/情绪，不冒充事实',
    draft_refs_json JSON NULL COMMENT '仅草稿编排的引用数组；发布时生成不可变version/ref并清空',
    create_by BIGINT NULL COMMENT '创建人ID',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_by BIGINT NULL COMMENT '修改人ID',
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '修改时间（UTC，应用显式维护）',
    remark VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (message_pk_id),
    CONSTRAINT fk_rmd_message FOREIGN KEY (message_pk_id) REFERENCES quantpf_research_message (pk_id),
    CONSTRAINT ck_rmd_draft_refs CHECK (draft_refs_json IS NULL OR JSON_TYPE(draft_refs_json) = 'ARRAY')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究消息当前正文及草稿引用编排';

CREATE TABLE quantpf_research_message_version (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    message_id BIGINT NOT NULL COMMENT '消息ID',
    version_no INT NOT NULL COMMENT '消息内发布版本号',
    payload_schema_version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '完整发布负载Schema版本',
    full_payload JSON NOT NULL COMMENT '不可变完整快照：metadata/detail/references，含授权质量与真实性评估审计',
    content_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '约定规范化完整负载SHA-256小写十六进制',
    published_at DATETIME(3) NOT NULL COMMENT '本版本实际发布时间（UTC）',
    available_at DATETIME(3) NOT NULL COMMENT '本版本可合法对外使用时间（UTC）',
    origin_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'SOURCE/MANUAL/AI；AI来源发布后仍保留标记',
    validation_state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '发布时必须PASSED；非事实层自动确认',
    published_by BIGINT NOT NULL COMMENT '发布授权的人类操作者ID；服务禁止AI服务账号自动发布',
    create_by BIGINT NULL COMMENT '创建人ID',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_by BIGINT NULL COMMENT '修改人ID（不可变记录，初始化后不修改）',
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '初始化审计时间（UTC，无自动更新）',
    remark VARCHAR(500) NULL COMMENT '备注（随版本冻结）',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rmv_message_version (message_id, version_no),
    KEY idx_rmv_available (available_at, message_id),
    CONSTRAINT fk_rmv_message FOREIGN KEY (message_id) REFERENCES quantpf_research_message (pk_id),
    CONSTRAINT ck_rmv_version CHECK (version_no >= 1),
    CONSTRAINT ck_rmv_schema CHECK (CHAR_LENGTH(TRIM(payload_schema_version)) BETWEEN 1 AND 32),
    CONSTRAINT ck_rmv_payload CHECK (JSON_TYPE(full_payload) = 'OBJECT' AND JSON_CONTAINS_PATH(full_payload, 'all', '$.metadata', '$.detail', '$.references') = 1 AND JSON_TYPE(JSON_EXTRACT(full_payload, '$.metadata')) = 'OBJECT' AND JSON_TYPE(JSON_EXTRACT(full_payload, '$.detail')) = 'OBJECT' AND JSON_TYPE(JSON_EXTRACT(full_payload, '$.references')) = 'ARRAY'),
    CONSTRAINT ck_rmv_hash CHECK (REGEXP_LIKE(content_hash, '^[0-9a-f]{64}$', 'c')),
    CONSTRAINT ck_rmv_origin CHECK (origin_type IN ('SOURCE','MANUAL','AI')),
    CONSTRAINT ck_rmv_validation CHECK (validation_state = 'PASSED'),
    CONSTRAINT ck_rmv_available CHECK (available_at >= published_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究消息不可变发布版本及引用完整快照';

-- 只修改本次新增表；复合FK同时保证发布指针归属本消息，避免跨消息指向。
ALTER TABLE quantpf_research_message
    ADD CONSTRAINT fk_rm_published_version FOREIGN KEY (pk_id, published_version_no)
        REFERENCES quantpf_research_message_version (message_id, version_no);

CREATE TABLE quantpf_research_message_ref (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    message_version_id BIGINT NOT NULL COMMENT '不可变发布版本ID；禁止挂在可变主表上',
    ref_no INT NOT NULL COMMENT '同一发布版本内引用顺序',
    ref_kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'SOURCE/REFERENCE/ATTACHMENT/BENEFICIARY/LOSER；每行仅一种用途',
    material_snapshot_id BIGINT NULL COMMENT '原始材料快照quantpf_data_raw_snapshot.pk_id',
    source_id BIGINT NULL COMMENT '数据源ID；与材料来源一致性服务校验',
    oss_id BIGINT NULL COMMENT '附件sys_oss.oss_id',
    ref_url VARCHAR(2048) NULL COMMENT '已验证的原文或参考URL',
    ref_title VARCHAR(255) NULL COMMENT '引用标题快照',
    object_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '受益/受损对象类型：INSTRUMENT/COMPANY/INDUSTRY/COMMODITY/REGION/OTHER',
    object_ref VARCHAR(128) NULL COMMENT '受益/受损对象稳定标识，非含糊简称',
    evidence TEXT NULL COMMENT '引用摘录或受益/受损传导依据',
    evidence_snapshot JSON NOT NULL COMMENT '不可变证据对象：授权/质量/时间/材料版本/哈希等；服务按kind校验Schema',
    create_by BIGINT NULL COMMENT '创建人ID',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_by BIGINT NULL COMMENT '修改人ID（不可变记录，初始化后不修改）',
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '初始化审计时间（UTC，无自动更新）',
    remark VARCHAR(500) NULL COMMENT '备注（随引用冻结）',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rmr_version_ref_no (message_version_id, ref_no),
    KEY idx_rmr_material (material_snapshot_id),
    CONSTRAINT fk_rmr_version FOREIGN KEY (message_version_id) REFERENCES quantpf_research_message_version (pk_id),
    CONSTRAINT fk_rmr_material FOREIGN KEY (material_snapshot_id) REFERENCES quantpf_data_raw_snapshot (pk_id),
    CONSTRAINT fk_rmr_source FOREIGN KEY (source_id) REFERENCES quantpf_data_source (pk_id),
    CONSTRAINT fk_rmr_oss FOREIGN KEY (oss_id) REFERENCES sys_oss (oss_id),
    CONSTRAINT ck_rmr_no CHECK (ref_no >= 1),
    CONSTRAINT ck_rmr_evidence_json CHECK (JSON_TYPE(evidence_snapshot) = 'OBJECT'),
    CONSTRAINT ck_rmr_url CHECK (ref_url IS NULL OR CHAR_LENGTH(TRIM(ref_url)) BETWEEN 1 AND 2048),
    CONSTRAINT ck_rmr_kind_fields CHECK (
        (ref_kind = 'SOURCE' AND source_id IS NOT NULL AND (material_snapshot_id IS NOT NULL OR ref_url IS NOT NULL) AND oss_id IS NULL AND object_type IS NULL AND object_ref IS NULL) OR
        (ref_kind = 'REFERENCE' AND (material_snapshot_id IS NOT NULL OR ref_url IS NOT NULL) AND oss_id IS NULL AND object_type IS NULL AND object_ref IS NULL) OR
        (ref_kind = 'ATTACHMENT' AND oss_id IS NOT NULL AND material_snapshot_id IS NULL AND source_id IS NULL AND ref_url IS NULL AND object_type IS NULL AND object_ref IS NULL) OR
        (ref_kind IN ('BENEFICIARY','LOSER') AND object_type IS NOT NULL AND object_type IN ('INSTRUMENT','COMPANY','INDUSTRY','COMMODITY','REGION','OTHER') AND object_ref IS NOT NULL AND CHAR_LENGTH(TRIM(object_ref)) BETWEEN 1 AND 128 AND evidence IS NOT NULL AND CHAR_LENGTH(TRIM(evidence)) > 0 AND oss_id IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究消息版本不可变来源附件及受益受损引用';

-- 发号协议：业务类型+Asia/Shanghai分钟为作用域；首次插入last_value=1即分配0000001。
-- 后续在数据库事务中SELECT ... FOR UPDATE后，受last_value<9999999保护地原子加一；
-- 首插唯一键冲突须重试获取已有行；不能SELECT MAX，也不能依赖Redis作为最终唯一性来源。
-- 耗尽返回明确错误，不允许回绕/复用/阻塞等待；事务回滚允许跳号，重试策略由服务统一实现。
CREATE TABLE quantpf_research_code_sequence (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    business_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'MESSAGE/SEMINAR_TASK；互不共享序号作用域',
    minute_bucket CHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Asia/Shanghai yyyyMMddHHmm；仅编码桶，审计时间UTC',
    `last_value` INT NOT NULL COMMENT '最后已分配的7位序号，1至9999999；MySQL保留字，SQL引用须加反引号',
    create_by BIGINT NULL COMMENT '创建人ID',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_by BIGINT NULL COMMENT '修改人ID',
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '修改时间（UTC，发号事务显式维护）',
    remark VARCHAR(500) NULL COMMENT '备注',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rcs_business_minute (business_type, minute_bucket),
    CONSTRAINT ck_rcs_business CHECK (business_type IN ('MESSAGE','SEMINAR_TASK')),
    CONSTRAINT ck_rcs_bucket CHECK (REGEXP_LIKE(minute_bucket, '^[0-9]{12}$', 'c')),
    CONSTRAINT ck_rcs_value CHECK (`last_value` BETWEEN 1 AND 9999999)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究业务类型及分钟作用域数据库原子发号序列';
