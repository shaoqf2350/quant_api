-- =====================================================================
-- QuantPF Step 2A/2B（任务 T2/T3）：一期缺口补齐数据表与菜单种子
-- 依据：《QuantPF一期菜单重构与核心能力补齐详细设计方案.md》§6.1
-- 包含：
--   1) quantpf_market_capability（市场能力分类配置 + 7 个默认市场种子）
--   2) quantpf_taxonomy（行业与概念同表分型：INDUSTRY / CONCEPT）
--   3) quantpf_instrument_taxonomy（标的-分类关联表，支持 is_primary 主行业约束）
--   4) quantpf_daily_factor（日线技术因子表：MA5/10/20/60、MACD、KDJ，供 Step 2B 使用）
--   5) quantpf_market_snapshot 幂等追加 pe_ttm / dv_ratio 列
--   6) 「基础配置」(2900) 下新增「市场能力配置」「行业与概念分类」菜单与按钮权限
-- =====================================================================

-- 1) 市场能力分类配置表
CREATE TABLE IF NOT EXISTS quantpf_market_capability (
    pk_id                     BIGINT        NOT NULL COMMENT '雪花主键',
    market_code               VARCHAR(32)   NOT NULL COMMENT '市场编码（CN_STOCK/US_STOCK/CN_FUTURES/GLOBAL_FUTURES/FOREX/GOLD/ETF等）',
    market_name               VARCHAR(64)   NOT NULL COMMENT '市场中文名称',
    asset_category            VARCHAR(32)   NOT NULL DEFAULT 'STOCK' COMMENT '资产大类（STOCK/FUTURES/FOREX/CRYPTO/ETF）',
    screen_enabled            TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否开通本地量化初筛（1是 0否）',
    external_research_enabled TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否允许外发 TradingAgents（1是 0否）',
    status                    CHAR(1)       NOT NULL DEFAULT '0' COMMENT '状态（0正常 1停用）',
    remark                    VARCHAR(255)  NULL     COMMENT '备注',
    create_time               DATETIME(3)   NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    update_time               DATETIME(3)   NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_market_code (market_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='市场能力分类配置表';

INSERT IGNORE INTO quantpf_market_capability
    (pk_id, market_code, market_name, asset_category, screen_enabled, external_research_enabled, status, remark)
VALUES
    (2155000000000000001, 'CN_STOCK',       '中国内地股票', 'STOCK',   1, 1, '0', 'A股主板/科创板/创业板'),
    (2155000000000000002, 'US_STOCK',       '美股',         'STOCK',   0, 0, '0', '美股市场（待接入数据源后开启）'),
    (2155000000000000003, 'CN_FUTURES',     '国内期货',     'FUTURES', 0, 1, '0', '国内商品与股指期货'),
    (2155000000000000004, 'GLOBAL_FUTURES', '海外期货',     'FUTURES', 0, 0, '0', '海外商品与指数期货'),
    (2155000000000000005, 'FOREX',          '外汇',         'FOREX',   0, 0, '0', '外汇主要货币对'),
    (2155000000000000006, 'GOLD',           '黄金',         'FUTURES', 0, 0, '0', '现货/期货黄金'),
    (2155000000000000007, 'ETF',            'ETF 基金',     'ETF',     0, 0, '0', '场内交易型开放式指数基金');

-- 2) 行业与概念分类表（同表存储，通过 taxonomy_type 严格区分 INDUSTRY / CONCEPT）
CREATE TABLE IF NOT EXISTS quantpf_taxonomy (
    pk_id         BIGINT       NOT NULL COMMENT '雪花主键',
    taxonomy_type VARCHAR(16)  NOT NULL COMMENT '分类体系：INDUSTRY=行业, CONCEPT=概念',
    code          VARCHAR(64)  NOT NULL COMMENT '分类编码（如 SW_BANK / CONCEPT_AI）',
    name          VARCHAR(128) NOT NULL COMMENT '分类名称',
    parent_code   VARCHAR(64)  NULL     COMMENT '父级分类编码（行业多级树用）',
    level         INT          NOT NULL DEFAULT 1 COMMENT '层级（1一级 2二级 3三级）',
    source        VARCHAR(32)  NOT NULL DEFAULT 'MANUAL' COMMENT '来源（SW/TUSHARE/MANUAL）',
    status        CHAR(1)      NOT NULL DEFAULT '0' COMMENT '状态（0正常 1停用）',
    remark        VARCHAR(255) NULL     COMMENT '备注',
    create_time   DATETIME(3)  NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    update_time   DATETIME(3)  NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_type_code (taxonomy_type, code),
    KEY idx_taxonomy_type_status (taxonomy_type, status),
    CONSTRAINT ck_taxonomy_type CHECK (taxonomy_type IN ('INDUSTRY', 'CONCEPT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='行业与概念基础分类表（同表分型）';

-- 3) 标的与行业/概念关联表（行业支持 is_primary=1 单主行业约束，概念支持多对多）
CREATE TABLE IF NOT EXISTS quantpf_instrument_taxonomy (
    pk_id         BIGINT          NOT NULL COMMENT '雪花主键',
    instrument_id BIGINT UNSIGNED NOT NULL COMMENT '标的 ID（quantpf_instrument.pk_id）',
    taxonomy_id   BIGINT          NOT NULL COMMENT '分类 ID（quantpf_taxonomy.pk_id）',
    taxonomy_type VARCHAR(16)     NOT NULL COMMENT '冗余分类体系（INDUSTRY/CONCEPT）',
    is_primary    TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '是否主行业（仅 INDUSTRY 可为 1，每只标的最多 1 个）',
    create_time   DATETIME(3)     NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_inst_tax (instrument_id, taxonomy_id),
    KEY idx_inst_type_primary (instrument_id, taxonomy_type, is_primary),
    KEY idx_tax_inst (taxonomy_id, instrument_id),
    CONSTRAINT fk_it_taxonomy FOREIGN KEY (taxonomy_id) REFERENCES quantpf_taxonomy (pk_id),
    CONSTRAINT ck_it_type CHECK (taxonomy_type IN ('INDUSTRY', 'CONCEPT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='标的与行业/概念关联表';

-- 4) 日线技术因子表（MA5/10/20/60、MACD、KDJ，供 Step 2B 使用）
CREATE TABLE IF NOT EXISTS quantpf_daily_factor (
    pk_id         BIGINT          NOT NULL COMMENT '雪花主键',
    instrument_id BIGINT UNSIGNED NOT NULL COMMENT '标的 ID',
    trade_date    DATE            NOT NULL COMMENT '交易日',
    ma5           DECIMAL(20,6)   NULL     COMMENT '5日均线',
    ma10          DECIMAL(20,6)   NULL     COMMENT '10日均线',
    ma20          DECIMAL(20,6)   NULL     COMMENT '20日均线',
    ma60          DECIMAL(20,6)   NULL     COMMENT '60日均线',
    macd_dif      DECIMAL(20,6)   NULL     COMMENT 'MACD DIF',
    macd_dea      DECIMAL(20,6)   NULL     COMMENT 'MACD DEA',
    macd_hist     DECIMAL(20,6)   NULL     COMMENT 'MACD 柱状值',
    kdj_k         DECIMAL(20,6)   NULL     COMMENT 'KDJ K值',
    kdj_d         DECIMAL(20,6)   NULL     COMMENT 'KDJ D值',
    kdj_j         DECIMAL(20,6)   NULL     COMMENT 'KDJ J值',
    calc_version  VARCHAR(32)     NOT NULL DEFAULT 'v1' COMMENT '计算版本',
    create_time   DATETIME(3)     NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    update_time   DATETIME(3)     NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_factor_inst_date (instrument_id, trade_date),
    KEY idx_factor_date (trade_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='日线核心技术因子表';

-- 5) 幂等为 quantpf_market_snapshot 追加 pe_ttm 与 dv_ratio 列（若表存在且列不存在）
SET @has_snap := (SELECT COUNT(*) FROM information_schema.tables
                  WHERE table_schema = DATABASE() AND table_name = 'quantpf_market_snapshot');

SET @has_pe_ttm := (SELECT COUNT(*) FROM information_schema.columns
                    WHERE table_schema = DATABASE() AND table_name = 'quantpf_market_snapshot' AND column_name = 'pe_ttm');
SET @sql_pe_ttm := IF(@has_snap > 0 AND @has_pe_ttm = 0,
    'ALTER TABLE quantpf_market_snapshot ADD COLUMN pe_ttm DECIMAL(16,6) NULL COMMENT ''市盈率TTM''',
    'SELECT 1');
PREPARE stmt_pe FROM @sql_pe_ttm; EXECUTE stmt_pe; DEALLOCATE PREPARE stmt_pe;

SET @has_dv_ratio := (SELECT COUNT(*) FROM information_schema.columns
                      WHERE table_schema = DATABASE() AND table_name = 'quantpf_market_snapshot' AND column_name = 'dv_ratio');
SET @sql_dv_ratio := IF(@has_snap > 0 AND @has_dv_ratio = 0,
    'ALTER TABLE quantpf_market_snapshot ADD COLUMN dv_ratio DECIMAL(12,6) NULL COMMENT ''股息率(%)''',
    'SELECT 1');
PREPARE stmt_dv FROM @sql_dv_ratio; EXECUTE stmt_dv; DEALLOCATE PREPARE stmt_dv;

-- 6) 「基础配置」(1761400000000002900) 下新增 2 个菜单与按钮权限（幂等）
INSERT INTO sys_menu (
    menu_id, menu_name, parent_id, order_num, path, component, query_param,
    is_frame, is_cache, menu_type, visible, status, perms, icon,
    create_dept, create_by, create_time, update_by, update_time, remark
)
VALUES
(1761400000000002910, '行业与概念分类', 1761400000000002900, 3, 'taxonomy', 'quant/taxonomy/index', '',
 'N', 'Y', 'C', '0', '0', 'quant:taxonomy:list', 'tree', NULL, NULL, UTC_TIMESTAMP(), NULL, UTC_TIMESTAMP(), '行业与概念基础分类及标的绑定'),
(1761400000000002911, '分类维护', 1761400000000002910, 1, '', '', '',
 'N', 'Y', 'F', '0', '0', 'quant:taxonomy:edit', '#', NULL, NULL, UTC_TIMESTAMP(), NULL, UTC_TIMESTAMP(), ''),
(1761400000000002920, '市场能力配置', 1761400000000002900, 4, 'market-capability', 'quant/market-capability/index', '',
 'N', 'Y', 'C', '0', '0', 'quant:market:capability:list', 'switch', NULL, NULL, UTC_TIMESTAMP(), NULL, UTC_TIMESTAMP(), '股市/期货/美股/外汇等市场能力开关'),
(1761400000000002921, '能力维护', 1761400000000002920, 1, '', '', '',
 'N', 'Y', 'F', '0', '0', 'quant:market:capability:edit', '#', NULL, NULL, UTC_TIMESTAMP(), NULL, UTC_TIMESTAMP(), ''),
(1761400000000002930, '技术因子与安全边际', 1761400000000002000, 2, 'factor', 'quant/factor/index', '',
 'N', 'Y', 'C', '0', '0', 'quant:factor:list', 'chart', NULL, NULL, UTC_TIMESTAMP(), NULL, UTC_TIMESTAMP(), 'MA5/10/20/60、MACD、KDJ 日线技术因子'),
(1761400000000002931, '因子重算', 1761400000000002930, 1, '', '', '',
 'N', 'Y', 'F', '0', '0', 'quant:factor:compute', '#', NULL, NULL, UTC_TIMESTAMP(), NULL, UTC_TIMESTAMP(), '')
ON DUPLICATE KEY UPDATE
    menu_name   = VALUES(menu_name),
    parent_id   = VALUES(parent_id),
    order_num   = VALUES(order_num),
    path        = VALUES(path),
    component   = VALUES(component),
    perms       = VALUES(perms),
    visible     = '0',
    status      = '0',
    update_time = UTC_TIMESTAMP();
