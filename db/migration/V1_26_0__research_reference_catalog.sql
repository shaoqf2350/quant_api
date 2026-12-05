-- Research reference catalogs (§22.2); MySQL 8.0.20+.
-- Disable entries instead of deleting or reassigning stable codes. Historical business
-- rows retain their own frozen references; deliberately no new FKs on historical tables.
CREATE TABLE quantpf_reference_country (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    country_code CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'ISO 3166-1 alpha-2',
    name_zh VARCHAR(128) NOT NULL,
    name_en VARCHAR(128) NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    source_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    create_by BIGINT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    update_by BIGINT NULL,
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT 'UTC；应用显式维护',
    remark VARCHAR(500) NULL,
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_qrc_code (country_code),
    CONSTRAINT ck_qrc_code CHECK (REGEXP_LIKE(country_code, '^[A-Z]{2}$', 'c')),
    CONSTRAINT ck_qrc_enabled CHECK (enabled IN (0,1)),
    CONSTRAINT ck_qrc_metadata CHECK (CHAR_LENGTH(TRIM(name_zh)) > 0 AND REGEXP_LIKE(source_version, '^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$', 'c'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究参考国家目录';

CREATE TABLE quantpf_reference_province (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    country_code CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    admin_region_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '带国家前缀的 ISO 3166-2 一级行政区完整码',
    display_name VARCHAR(128) NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    source_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    create_by BIGINT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    update_by BIGINT NULL,
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT 'UTC；应用显式维护',
    remark VARCHAR(500) NULL,
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_qrp_country_region (country_code, admin_region_code),
    CONSTRAINT fk_qrp_country FOREIGN KEY (country_code) REFERENCES quantpf_reference_country (country_code),
    CONSTRAINT ck_qrp_code CHECK (REGEXP_LIKE(admin_region_code, CONCAT('^', country_code, '-[A-Z0-9]{1,3}$'), 'c')),
    CONSTRAINT ck_qrp_enabled CHECK (enabled IN (0,1)),
    CONSTRAINT ck_qrp_metadata CHECK (CHAR_LENGTH(TRIM(display_name)) > 0 AND REGEXP_LIKE(source_version, '^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$', 'c'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研究参考一级行政区目录';

CREATE TABLE quantpf_research_market_capability (
    pk_id BIGINT NOT NULL COMMENT '主键（雪花ID）',
    market_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    asset_class VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '与研讨标的资产分类一致',
    capability_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 0 COMMENT '无记录或未通过适配器/就绪/授权检查均不等同于允许',
    policy_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    disabled_reason VARCHAR(500) NULL COMMENT '可展示的业务原因，不含密钥、内部地址等',
    readiness_calendar_id BIGINT NULL COMMENT '仅在能力对应唯一日历时绑定；其余按已有标的日历解析',
    create_by BIGINT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    update_by BIGINT NULL,
    update_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT 'UTC；应用显式维护',
    remark VARCHAR(500) NULL,
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_qrmc_market_asset_use (market_code, asset_class, capability_code),
    KEY idx_qrmc_use_asset_market (capability_code, asset_class, market_code),
    CONSTRAINT fk_qrmc_calendar FOREIGN KEY (readiness_calendar_id) REFERENCES quantpf_calendar_def (pk_id),
    CONSTRAINT ck_qrmc_market CHECK (REGEXP_LIKE(market_code, '^[A-Z0-9][A-Z0-9_]{0,31}$', 'c')),
    CONSTRAINT ck_qrmc_asset CHECK (asset_class IN ('STOCK','FUTURES','OPTION','FUND','BOND','FOREX','CRYPTO','SPOT','INDEX','OTHER')),
    CONSTRAINT ck_qrmc_use CHECK (capability_code IN ('RESOLVE','SNAPSHOT','SCREEN','EXTERNAL_RESEARCH')),
    CONSTRAINT ck_qrmc_enabled CHECK (enabled IN (0,1)),
    CONSTRAINT ck_qrmc_version CHECK (REGEXP_LIKE(policy_version, '^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$', 'c'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='研讨市场×资产×用途能力白名单';
