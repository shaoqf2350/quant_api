-- V1_40_0  财务点时字段（详设 §3.5）
-- 目的：D13 的 announceDate/publishedAt/availableAt/unit 可做点时过滤；data_schema_version 支持财务 Schema 版本。
-- 前置：quantpf_financial_statement 已存在（V1_2_0）。
-- 回滚：删除 idx_fin_available 与五列。

ALTER TABLE quantpf_financial_statement
  ADD COLUMN announce_date DATETIME(3) NULL COMMENT '公告日（UTC）' AFTER report_period,
  ADD COLUMN published_at DATETIME(3) NULL COMMENT '发布日（UTC）' AFTER announce_date,
  ADD COLUMN available_at DATETIME(3) NULL COMMENT '本系统首次可用时间（UTC）' AFTER published_at,
  ADD COLUMN unit VARCHAR(16) NULL COMMENT '金额单位：元/万元/亿元' AFTER currency,
  ADD COLUMN data_schema_version VARCHAR(32) NULL COMMENT '财务数据Schema版本' AFTER data,
  ADD KEY idx_fin_available (instrument_id, available_at);
