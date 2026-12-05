-- Bind each HMAC nonce to one event and exact signed payload in its authentication scope.
CREATE TABLE quantpf_research_integration_nonce (
    environment VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    service_principal VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    nonce VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    raw_body_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    signed_at DATETIME(3) NOT NULL,
    PRIMARY KEY(environment,provider,service_principal,nonce),
    KEY idx_qrin_signed_at(signed_at)
) ENGINE=InnoDB COMMENT='研讨回调重放保护；只清理已远超验签时间窗的 nonce';
