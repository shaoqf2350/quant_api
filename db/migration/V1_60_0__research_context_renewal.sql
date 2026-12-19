-- =====================================================================
-- V1_60_0  研讨取数凭证签发台账（门禁 2 · “按 PCode 同绑定续签”，2026-12-15）
-- 用途：
--   1) 记录每次签发（ISSUE）与续签（RENEW），供“同一 PCode 24 小时内 ≤3 次”统计；
--   2) 续签成功时把该 PCode 下全部旧 jti 置 revoked=1，实现“新生成后立即作废旧 jti”。
-- 兼容：仅新增表，不改既有结构；旧凭证（本表无记录）按“未作废”处理。
-- 执行：MySQL 8.0.30+；先在隔离库重放，再按部署顺序上线。
-- =====================================================================

CREATE TABLE quantpf_research_context_renewal (
    pk_id         BIGINT       NOT NULL COMMENT '主键（雪花ID）',
    p_code        VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '研讨批次号 PCode',
    grant_id      VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '外发授权号 grantId',
    environment   VARCHAR(32)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '目标环境',
    as_of         VARCHAR(40)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '凭证绑定的取数时点（UTC ISO-8601）',
    analysis_date VARCHAR(10)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '凭证绑定的分析日',
    jti           VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '凭证唯一标识（载荷 jti）',
    kind          VARCHAR(16)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '签发类型：ISSUE/RENEW',
    expires_at    DATETIME(3)  NOT NULL COMMENT '该 jti 的凭证到期时间（UTC）',
    revoked       TINYINT      NOT NULL DEFAULT 0 COMMENT '0有效/1已作废（被续签替换）',
    create_time   DATETIME(3)  NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '记录时间（UTC）',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_rcr_jti (jti),
    KEY idx_rcr_pcode_time (p_code, create_time),
    CONSTRAINT ck_rcr_kind CHECK (kind IN ('ISSUE','RENEW')),
    CONSTRAINT ck_rcr_revoked CHECK (revoked IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='研讨取数凭证签发台账（续签限流与 jti 作废依据）';
