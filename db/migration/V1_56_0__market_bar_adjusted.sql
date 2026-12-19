-- =============================================================================
-- V1_56_0 复权行情独立表（quantpf_market_bar_adjusted）
--
-- 背景（用户 2026-12-13 决策，方案 B）：
--   既有 quantpf_market_bar 的唯一键是 (instrument_id, timeframe, bar_time)，
--   不含 source 与 adjust_flag，导致「同一标的同一天」只能存一行——
--   不复权/前复权/后复权三种口径**无法并存**。实测腾讯前复权采集 9 根全部撞键
--   （inserted=0 / skipped=9），属于结构性阻塞。
--
--   解决方式：不复权（adjust_flag='none'）继续留在 quantpf_market_bar 不动；
--   前复权(qfq)/后复权(hfq)落到本表，唯一键显式包含 (instrument_id, timeframe,
--   bar_time, adjust_flag, source)，从而：
--     1) 三套口径可同时存在且互不覆盖；
--     2) 既有 7.7 万行行情与 D1 查询语义完全不受影响（零迁移风险）；
--     3) 同一口径下不同来源仍可并存（source 进键），为将来多源比对留空间。
--
-- 口径约定（必须与代码一致，改动需同步 BarAdjustmentService 与 D1 provider）：
--   * adjust_flag 只允许 'qfq'（前复权）/ 'hfq'（后复权），**不允许 'none'**——
--     不复权数据一律写 quantpf_market_bar，不得双写本表，避免两份事实源打架。
--   * base_bar_pk_id 记录该行对应不复权行的 pk_id（可空）：便于反查原始价与做复权校验；
--     跨来源或早期无对应行时为 NULL，不强行填充。
--   * pit_version 记录复权算法/版本（如 'qfq-daily-v1'），用于历史复算溯源。
--   * 本表**不参与** TA 的默认 market.bars 出数；D1 仅在请求 adjust=qfq/hfq 时改读本表，
--     且必须在响应 warnings 中标注实际口径与来源。
--
-- 回滚：DROP TABLE quantpf_market_bar_adjusted;（本表为新增表，不触碰既有数据）
-- =============================================================================

CREATE TABLE IF NOT EXISTS `quantpf_market_bar_adjusted` (
  `pk_id`            bigint unsigned NOT NULL                COMMENT '主键（雪花ID）',
  `instrument_id`    bigint unsigned NOT NULL                COMMENT '标的ID，关联 quantpf_instrument.pk_id',
  `timeframe`        varchar(16)  NOT NULL                   COMMENT '周期：DAY/WEEK/MONTH',
  `bar_time`         datetime(6)  NOT NULL                   COMMENT 'K线时间（UTC，取交易日 00:00，与主表同口径）',
  `adjust_flag`      varchar(8)   NOT NULL                   COMMENT '复权口径：qfq 前复权 / hfq 后复权（禁止 none）',
  `source`           varchar(64)  NOT NULL                   COMMENT '来源编码，如 TENCENT',
  `open_price`       decimal(24,8) NOT NULL                  COMMENT '开盘价（复权后）',
  `high_price`       decimal(24,8) NOT NULL                  COMMENT '最高价（复权后）',
  `low_price`        decimal(24,8) NOT NULL                  COMMENT '最低价（复权后）',
  `close_price`      decimal(24,8) NOT NULL                  COMMENT '收盘价（复权后）',
  `volume`           decimal(30,8) DEFAULT NULL              COMMENT '成交量，统一为「股」（源为手时已×100）',
  `turnover`         decimal(30,8) DEFAULT NULL              COMMENT '成交额；源不提供时为 NULL，不填0',
  `turnover_rate`    decimal(20,8) DEFAULT NULL              COMMENT '换手率；源不提供时为 NULL，不填0',
  `base_bar_pk_id`   bigint unsigned DEFAULT NULL            COMMENT '对应不复权行的 pk_id（可空；用于反查原始价）',
  `adjust_factor`    decimal(24,8) DEFAULT NULL              COMMENT '复权因子（close_adjusted/close_raw）；无法确定时为 NULL',
  `pit_version`      varchar(40)  DEFAULT NULL               COMMENT '复权算法/版本标识，如 qfq-daily-v1',
  `available_at`     datetime(3)  DEFAULT NULL               COMMENT '首次可用时间（UTC，点时查询用）',
  `quality_status`   varchar(24)  DEFAULT NULL               COMMENT 'READY/PARTIAL（与主表同语义）',
  `created_at`       datetime(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '创建时间',
  `updated_at`       datetime(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '更新时间',
  `remark`           varchar(500) DEFAULT NULL               COMMENT '备注（采集批次、异常说明等）',
  PRIMARY KEY (`pk_id`),
  -- 关键：口径与来源进唯一键，才能使 qfq/hfq 与多来源并存且幂等
  UNIQUE KEY `uk_market_bar_adjusted` (`instrument_id`,`timeframe`,`bar_time`,`adjust_flag`,`source`),
  KEY `idx_mba_lookup`  (`instrument_id`,`timeframe`,`adjust_flag`,`bar_time`),
  KEY `idx_mba_avail`   (`instrument_id`,`bar_time`,`available_at`),
  KEY `idx_mba_base`    (`base_bar_pk_id`),
  CONSTRAINT `fk_mba_instrument` FOREIGN KEY (`instrument_id`) REFERENCES `quantpf_instrument` (`pk_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='复权行情表：qfq/hfq 与不复权行情分表存储，避免唯一键冲突；不复权仍写 quantpf_market_bar';
