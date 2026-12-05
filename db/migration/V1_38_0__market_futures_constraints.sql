-- V1_38_0  市场/资产模型与 V1_32 修正（详设 §3.3）
-- 目的：解除 market_capability 对 FUTURES 的错误禁止；扩展 instrument.product_type 与 market_code/asset_class。
-- 说明：DROP CONSTRAINT 不等于开放能力；能力仍由 enabled=1 + ResearchMarketCapabilitySupport + 任务授权三重门禁控制。
-- 前置：V1_28_0 / V1_32_0 已应用；无期货能力行、无期货标的。
-- 回滚：删 idx_instrument_market_asset、ck_quantpf_instrument_asset、market_code/asset_class；
--       恢复 ck_quantpf_instrument_product_type 为 ('STOCK','FUTURE')；再恢复 ck_qrmc_canonical_asset。

ALTER TABLE quantpf_research_market_capability
  DROP CHECK ck_qrmc_canonical_asset;

ALTER TABLE quantpf_instrument
  DROP CHECK ck_quantpf_instrument_product_type;

ALTER TABLE quantpf_instrument
  ADD CONSTRAINT ck_quantpf_instrument_product_type CHECK (product_type IN
    ('STOCK','FUTURE','SPOT','FOREX','FUND','OPTION','BOND','INDEX','CRYPTO','OTHER')),
  ADD COLUMN market_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL
    COMMENT '内部市场码：CN_STOCK/CN_FUTURES/FOREX/...' AFTER product_type,
  ADD COLUMN asset_class VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL
    COMMENT 'STOCK/FUTURES/OPTION/FUND/BOND/FOREX/CRYPTO/SPOT/INDEX/OTHER' AFTER market_code,
  ADD CONSTRAINT ck_quantpf_instrument_asset CHECK (
    asset_class IS NULL OR asset_class IN
    ('STOCK','FUTURES','OPTION','FUND','BOND','FOREX','CRYPTO','SPOT','INDEX','OTHER')
  ),
  ADD KEY idx_instrument_market_asset (market_code, asset_class, status);

-- 映射规则（服务层，不在库内混写）：
--   instrument.product_type='FUTURE'  <->  seminar_subject.asset_class='FUTURES'
--   由 InstrumentAssetMapper.toSubjectAsset() 完成。
-- 对外 symbol/venue 规则见详设 §3.3「全市场 symbol/venue 规则（V1.3.3）」。
