ALTER TABLE quantpf_research_market_capability
    ADD CONSTRAINT ck_qrmc_canonical_asset CHECK (asset_class<>'FUTURES');
