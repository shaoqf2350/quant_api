-- V1_41_0  消息字段与 ticker/标签（详设 §3.6）
-- 目的：D6–D9 的 category/importance/dedupeKey/tickers/tags 有落点；消息仍以消息中心已发布版本为唯一来源。
-- 前置：quantpf_research_message（V1_22_0）、quantpf_research_message_version 已存在。
-- 回滚：先删两表，再删 message 三列与约束。

ALTER TABLE quantpf_research_message
  ADD COLUMN category VARCHAR(64) NULL COMMENT '消息分类' AFTER sub_type,
  ADD COLUMN importance DECIMAL(5,4) NULL COMMENT '重要性 0-1' AFTER category,
  ADD COLUMN dedupe_key VARCHAR(128) NULL COMMENT '去重键' AFTER importance,
  ADD KEY idx_msg_dedupe (dedupe_key),
  ADD CONSTRAINT ck_rm_importance CHECK (importance IS NULL OR importance BETWEEN 0 AND 1);

CREATE TABLE quantpf_research_message_ticker (
    pk_id BIGINT NOT NULL,
    message_version_id BIGINT NOT NULL,
    instrument_pk_id BIGINT UNSIGNED NULL,
    ticker VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    relation VARCHAR(24) NULL COMMENT 'PRIMARY/RELATED/PEER',
    weight DECIMAL(10,6) NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rmt_version_ticker (message_version_id, ticker),
    KEY idx_rmt_ticker (ticker),
    CONSTRAINT fk_rmt_version FOREIGN KEY (message_version_id) REFERENCES quantpf_research_message_version (pk_id),
    CONSTRAINT fk_rmt_instrument FOREIGN KEY (instrument_pk_id) REFERENCES quantpf_instrument (pk_id),
    CONSTRAINT ck_rmt_ticker CHECK (CHAR_LENGTH(TRIM(ticker)) BETWEEN 1 AND 64)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='消息发布版本关联标的';

CREATE TABLE quantpf_research_message_tag (
    pk_id BIGINT NOT NULL,
    message_version_id BIGINT NOT NULL,
    tag_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
      COMMENT 'INDUSTRY/POLICY_AREA/AFFECTED_MARKET/AFFECTED_INDUSTRY/TOPIC',
    tag_value VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source VARCHAR(64) NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rmg_version_tag (message_version_id, tag_type, tag_value),
    KEY idx_rmg_type_value (tag_type, tag_value),
    CONSTRAINT fk_rmg_version FOREIGN KEY (message_version_id) REFERENCES quantpf_research_message_version (pk_id),
    CONSTRAINT ck_rmg_type CHECK (tag_type IN
      ('INDUSTRY','POLICY_AREA','AFFECTED_MARKET','AFFECTED_INDUSTRY','TOPIC'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='消息发布版本行业/政策/市场标签';
