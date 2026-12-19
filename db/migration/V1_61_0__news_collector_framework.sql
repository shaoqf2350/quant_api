-- =============================================================================
-- V1_61_0  临时多源采集模块（quantpf-news-collector）第一阶段：独立表
--
-- 边界：不改现有巨潮采集链路、不改既有消息表结构；新表统一 quantpf_collector_* 前缀。
-- 说明：
--   1) 采集适配/引擎默认关闭（quantpf.collector.enabled=false），源默认 enabled=0；
--   2) 消息中心入库（CollectorSink 实现）与真实源适配器在阶段 2 接入，本迁移仅建框架表；
--   3) 所有时间列统一 UTC；内容枚举使用大写稳定编码；
--   4) 仅在 MySQL 8.0.30+ 执行（与主项目要求一致）。
-- =============================================================================

CREATE TABLE IF NOT EXISTS quantpf_collector_source (
    source_code          VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '来源编码（与 quantpf_data_source.source_code 对应）',
    display_name         VARCHAR(128) NOT NULL COMMENT '展示名',
    market_code          VARCHAR(32)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '市场：CN_STOCK / CN_FUTURES 等',
    content_kind         VARCHAR(24)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '内容类型：ANNOUNCEMENT/FLASH/NEWS/RESEARCH/POLICY',
    scope_type           VARCHAR(24)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '范围：WATCHLIST（A股自选）/ MARKET_ALL（期货全市场）',
    route_tier           VARCHAR(16)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '采集档：RSS/RSSHUB/JSON/HTML',
    endpoint_template    VARCHAR(1024) NOT NULL COMMENT '入口模板（禁止写密钥；参数在 params_json）',
    params_json          JSON NULL COMMENT '请求参数（非敏感）',
    schedule_interval_sec INT NOT NULL DEFAULT 900 COMMENT '轮询周期（秒）',
    stale_after_sec      INT NOT NULL DEFAULT 3600 COMMENT '最新条目停滞阈值（秒）',
    rate_limit_per_min   INT NOT NULL DEFAULT 60 COMMENT '每分钟最大请求数',
    max_retries          INT NOT NULL DEFAULT 2 COMMENT '单次运行最大重试次数',
    parser_key           VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '解析器标识',
    parser_version       VARCHAR(32)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '解析器版本（与源码版本绑定）',
    egress_profile       VARCHAR(32)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DIRECT' COMMENT '出口档：DIRECT 或命名代理档',
    enabled              TINYINT NOT NULL DEFAULT 0 COMMENT '0停用/1启用（新源必须先通过实测清单）',
    priority             INT NOT NULL DEFAULT 100 COMMENT '调度优先级（小者先）',
    next_due_at          DATETIME(3) NULL COMMENT '下次到期采集时间（UTC）',
    health_status        VARCHAR(16)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DEGRADED/PAUSED',
    consecutive_failures INT NOT NULL DEFAULT 0 COMMENT '连续失败次数',
    last_success_at      DATETIME(3) NULL COMMENT '最近一次成功运行时间（UTC）',
    last_item_at         DATETIME(3) NULL COMMENT '最近一条采集项的源发布时间（UTC）',
    last_error_code      VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '最近错误码',
    last_error_at        DATETIME(3) NULL COMMENT '最近错误时间（UTC）',
    mute_until           DATETIME(3) NULL COMMENT '限流/退避静默截止时间（UTC）',
    row_version          INT NOT NULL DEFAULT 0 COMMENT '乐观版本（每次状态更新+1）',
    create_time          DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_time          DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '更新时间（UTC）',
    update_by            BIGINT NULL COMMENT '最近操作人',
    PRIMARY KEY (source_code),
    KEY idx_collector_source_due (enabled, next_due_at, priority),
    KEY idx_collector_source_market (market_code, content_kind),
    CONSTRAINT ck_collector_source_kind CHECK (content_kind IN ('ANNOUNCEMENT','FLASH','NEWS','RESEARCH','POLICY')),
    CONSTRAINT ck_collector_source_scope CHECK (scope_type IN ('WATCHLIST','MARKET_ALL')),
    CONSTRAINT ck_collector_source_tier CHECK (route_tier IN ('RSS','RSSHUB','JSON','HTML')),
    CONSTRAINT ck_collector_source_health CHECK (health_status IN ('ACTIVE','DEGRADED','PAUSED')),
    CONSTRAINT ck_collector_source_enabled CHECK (enabled IN (0,1)),
    CONSTRAINT ck_collector_source_interval CHECK (schedule_interval_sec > 0 AND stale_after_sec > 0 AND rate_limit_per_min > 0 AND max_retries >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='临时多源采集：源与路由/健康配置（默认关闭；阶段1框架）';

CREATE TABLE IF NOT EXISTS quantpf_collector_watchlist (
    pk_id        BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    market_code  VARCHAR(32)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '市场（当前仅 CN_STOCK）',
    symbol       VARCHAR(16)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'A股 6 位代码',
    enabled      TINYINT NOT NULL DEFAULT 1 COMMENT '0停用/1启用',
    added_by     BIGINT NULL COMMENT '加入人（管理员用户ID）',
    create_time  DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    update_time  DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '更新时间（UTC）',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_collector_watchlist (market_code, symbol),
    CONSTRAINT ck_collector_watchlist_enabled CHECK (enabled IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='临时多源采集：A股自选池（管理员维护；期货全市场不走本表）';

CREATE TABLE IF NOT EXISTS quantpf_collector_cursor (
    source_code      VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '来源编码',
    scope_key        VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '' COMMENT '范围键（空=全局；A股可放 symbol）',
    last_item_time   DATETIME(3) NULL COMMENT '最近已处理条目的源时间（UTC）',
    last_external_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '最近已处理条目的外部ID',
    page_cursor      VARCHAR(512) NULL COMMENT '上游分页游标（如有）',
    update_time      DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '更新时间（UTC）',
    PRIMARY KEY (source_code, scope_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='临时多源采集：增量游标';

CREATE TABLE IF NOT EXISTS quantpf_collector_raw (
    raw_id       BIGINT NOT NULL AUTO_INCREMENT COMMENT '原始记录ID',
    source_code  VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '来源编码',
    request_url  VARCHAR(1024) NULL COMMENT '请求URL（不含密钥）',
    http_status  INT NULL COMMENT 'HTTP状态码，0表示传输异常',
    content_type VARCHAR(128) NULL COMMENT '响应内容类型',
    content_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原始响应体SHA-256（hex）',
    storage_ref  VARCHAR(512) NULL COMMENT '外部原件存储引用（如私有OSS对象键）',
    body         MEDIUMTEXT NULL COMMENT '原始响应体（文本；大文件另存storage_ref）',
    byte_size    INT NULL COMMENT '字节数',
    fetched_at   DATETIME(3) NOT NULL COMMENT '抓取时间（UTC）',
    create_time  DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '记录时间（UTC）',
    PRIMARY KEY (raw_id),
    KEY idx_collector_raw_source_time (source_code, fetched_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='临时多源采集：原始响应留证（重放/审计；与消息中心分离）';

CREATE TABLE IF NOT EXISTS quantpf_collector_run_log (
    run_id          BIGINT NOT NULL AUTO_INCREMENT COMMENT '运行ID',
    source_code     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '来源编码',
    started_at      DATETIME(3) NOT NULL COMMENT '开始时间（UTC）',
    finished_at     DATETIME(3) NOT NULL COMMENT '结束时间（UTC）',
    status          VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'SUCCESS/FAILED',
    fetched_count   INT NOT NULL DEFAULT 0 COMMENT '解析出的条目数',
    created_count   INT NOT NULL DEFAULT 0 COMMENT '新入库数（sink 返回 CREATED）',
    duplicate_count INT NOT NULL DEFAULT 0 COMMENT '重复数（sink 返回 DUPLICATE）',
    failed_count    INT NOT NULL DEFAULT 0 COMMENT '写入/校验失败数',
    attempts        INT NOT NULL DEFAULT 1 COMMENT '本次抓取尝试次数（含重试）',
    error_code      VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '失败错误码',
    error_message   VARCHAR(500) NULL COMMENT '失败摘要（不含密钥）',
    create_time     DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '记录时间（UTC）',
    PRIMARY KEY (run_id),
    KEY idx_collector_run_source_time (source_code, started_at),
    CONSTRAINT ck_collector_run_status CHECK (status IN ('SUCCESS','FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='临时多源采集：单源运行日志';

CREATE TABLE IF NOT EXISTS quantpf_collector_alert (
    alert_id    BIGINT NOT NULL AUTO_INCREMENT COMMENT '告警记录ID',
    alert_key   VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '去重/幂等键（UUID）',
    source_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '来源编码',
    event       VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'ALERT/RECOVERED',
    alert_type  VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'CONSECUTIVE_FAILURES/RECOVERED 等',
    health_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '事件时来源健康状态',
    message     VARCHAR(1000) NOT NULL COMMENT '对外告警文本（不含密钥）',
    published   TINYINT NOT NULL DEFAULT 0 COMMENT '0未发布/1已发布系统消息',
    resolved_at DATETIME(3) NULL COMMENT 'ALERT 的解决时间（UTC）',
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '创建时间（UTC）',
    PRIMARY KEY (alert_id),
    UNIQUE KEY uk_collector_alert_key (alert_key),
    KEY idx_collector_alert_source_time (source_code, create_time),
    CONSTRAINT ck_collector_alert_event CHECK (event IN ('ALERT','RECOVERED')),
    CONSTRAINT ck_collector_alert_health CHECK (health_status IN ('ACTIVE','DEGRADED','PAUSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='临时多源采集：告警历史（消息盒子 30 天之外仍可查）';
