-- 首批仅开放 A 股股票台账身份解析；必须配套部署 CnStockResolveCapability。
-- 不插入其他市场或用途，不自动覆盖既有策略或主键冲突。
INSERT INTO quantpf_research_market_capability
    (pk_id, market_code, asset_class, capability_code, enabled, policy_version, disabled_reason, remark)
VALUES
    (1761400000000028001, 'CN_STOCK', 'STOCK', 'RESOLVE', 1,
     'first-wave-20261125-v1', NULL,
     '首批仅开放A股股票台账身份解析；其余市场与用途保持默认拒绝');
