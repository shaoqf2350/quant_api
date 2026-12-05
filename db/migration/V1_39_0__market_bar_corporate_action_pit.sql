-- V1_39_0  行情/公司行动字段（详设 §3.4）
-- 目的：D1/D2 的 amount/turnoverRate/preClose/openInterest/settlementPrice/limitUp/limitDown 与 D4 的 recordDate/payDate 有落点；
--       点时过滤用 available_at。
-- 语义：market_bar.turnover 是成交额，D1 的 amount 直接映射 turnover，不新增重复列。
-- 前置：market_bar = 0 行、corporate_action 可在线 DDL；data_source_interface 已存在。
-- 回滚：先删 fk_bar_source_interface，再删索引与列。

ALTER TABLE quantpf_market_bar
  ADD COLUMN turnover_rate DECIMAL(20,8) NULL COMMENT '换手率' AFTER turnover,
  ADD COLUMN adjust_flag VARCHAR(8) NULL COMMENT 'qfq/hfq/none' AFTER turnover_rate,
  ADD COLUMN open_interest DECIMAL(30,8) NULL COMMENT '期货持仓量' AFTER adjust_flag,
  ADD COLUMN settlement_price DECIMAL(24,8) NULL COMMENT '期货结算价' AFTER open_interest,
  ADD COLUMN pre_close DECIMAL(24,8) NULL COMMENT '前收' AFTER settlement_price,
  ADD COLUMN limit_up DECIMAL(24,8) NULL COMMENT '涨停价' AFTER pre_close,
  ADD COLUMN limit_down DECIMAL(24,8) NULL COMMENT '跌停价' AFTER limit_up,
  ADD COLUMN available_at DATETIME(3) NULL COMMENT '本系统首次可用时间（UTC）' AFTER limit_down,
  ADD COLUMN source_interface_id BIGINT NULL COMMENT '数据源接口ID' AFTER available_at,
  ADD COLUMN quality_status VARCHAR(24) NULL COMMENT 'READY/PARTIAL' AFTER source_interface_id,
  ADD COLUMN pit_version VARCHAR(32) NULL COMMENT '点时版本' AFTER quality_status,
  ADD KEY idx_bar_available (instrument_id, bar_time, available_at),
  ADD CONSTRAINT fk_bar_source_interface FOREIGN KEY (source_interface_id)
    REFERENCES quantpf_data_source_interface (pk_id);

ALTER TABLE quantpf_corporate_action
  ADD COLUMN record_date DATETIME(3) NULL COMMENT '股权登记日（UTC）' AFTER effective_date,
  ADD COLUMN pay_date DATETIME(3) NULL COMMENT '派息日（UTC）' AFTER record_date,
  ADD COLUMN available_at DATETIME(3) NULL COMMENT '本系统首次可用时间（UTC）' AFTER pay_date,
  ADD KEY idx_ca_available (instrument_id, available_at);
