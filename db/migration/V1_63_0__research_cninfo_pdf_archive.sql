-- =============================================================================
-- V1_63_0  巨潮公告 PDF 本地归档与 4 小时定时留证
--
-- 边界：不改现有消息/版本/正文表；只新增两张事实表。
-- 用途：记录“真实下载过哪份巨潮 PDF”，供个人研究留证；不对外分发。
-- 依赖：应用侧 quantpf.research.data.cninfo.pdf-archive.*；脚本在
--       quantpf-research/src/main/resources/scripts/cninfo_pdf_archive.py。
-- 说明：
--   1) 时间列统一 UTC；disclosure_date 为 Asia/Shanghai 披露日；
--   2) 同一 announcement_id + pdf_sha256 唯一，重复运行幂等；
--   3) 本迁移不开启任务 5、不接 sink、不改巨潮主线。
-- =============================================================================

CREATE TABLE IF NOT EXISTS quantpf_research_cninfo_pdf_archive_run (
    run_id         BIGINT       NOT NULL COMMENT '运行ID（雪花）',
    started_at     DATETIME(3)  NOT NULL COMMENT '开始时间（UTC）',
    finished_at    DATETIME(3)  NOT NULL COMMENT '结束时间（UTC）',
    status         VARCHAR(16)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL
                   COMMENT 'SUCCESS/PARTIAL/FAILED/SKIPPED',
    scanned        INT          NOT NULL DEFAULT 0 COMMENT '扫描公告数',
    downloaded     INT          NOT NULL DEFAULT 0 COMMENT '新下载 PDF 数',
    skipped        INT          NOT NULL DEFAULT 0 COMMENT '已存在跳过数',
    failed         INT          NOT NULL DEFAULT 0 COMMENT '失败数',
    error_message  VARCHAR(500) NULL COMMENT '失败摘要（不含凭证）',
    create_time    DATETIME(3)  NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '记录时间（UTC）',
    PRIMARY KEY (run_id),
    KEY idx_cninfo_pdf_run_time (started_at),
    CONSTRAINT ck_cninfo_pdf_run_status CHECK (status IN ('SUCCESS','PARTIAL','FAILED','SKIPPED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='巨潮公告 PDF 归档运行记录（4 小时一次，个人留证）';

CREATE TABLE IF NOT EXISTS quantpf_research_cninfo_pdf_archive (
    pk_id             BIGINT       NOT NULL COMMENT '主键（雪花）',
    run_id            BIGINT       NOT NULL COMMENT '归档运行ID',
    source_code       VARCHAR(32)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'CNINFO'
                      COMMENT '来源编码',
    announcement_id   VARCHAR(32)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL
                      COMMENT '巨潮 announcementId',
    symbol            VARCHAR(16)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '6位代码',
    org_id            VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '巨潮 orgId',
    title             VARCHAR(500) NOT NULL COMMENT '公告标题',
    disclosure_date   DATE         NOT NULL COMMENT '披露日（Asia/Shanghai）',
    announcement_time DATETIME(3)  NULL COMMENT '来源披露时刻（UTC）',
    pdf_url           VARCHAR(1024) NOT NULL COMMENT '官方 PDF 直链',
    pdf_sha256        CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL
                      COMMENT 'PDF SHA-256（hex）',
    pdf_bytes         BIGINT       NOT NULL COMMENT 'PDF 字节数',
    content_type      VARCHAR(128) NULL COMMENT '响应 Content-Type',
    local_path        VARCHAR(1024) NOT NULL COMMENT '本地私有归档路径',
    downloaded_at     DATETIME(3)  NOT NULL COMMENT '下载/发现时间（UTC）',
    proof_status      VARCHAR(16)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL
                      COMMENT 'ARCHIVED（本次下载）/EXISTING（已有文件）',
    create_time       DATETIME(3)  NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '记录时间（UTC）',
    PRIMARY KEY (pk_id),
    UNIQUE KEY uk_cninfo_pdf_ann_sha (announcement_id, pdf_sha256),
    KEY idx_cninfo_pdf_symbol_date (symbol, disclosure_date),
    KEY idx_cninfo_pdf_run (run_id),
    CONSTRAINT ck_cninfo_pdf_proof CHECK (proof_status IN ('ARCHIVED','EXISTING'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='巨潮公告 PDF 归档事实（原始 PDF 元数据 + SHA-256 留证）';
