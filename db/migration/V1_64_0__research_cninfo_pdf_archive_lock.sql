-- =============================================================================
-- V1_64_0  巨潮 PDF 归档单实例租约锁
--
-- 目的：防止多实例同时调度同一归档任务；租约过期自动可被其他实例接管。
-- 边界：只新增一张锁表；不影响任务 5、不接 sink、不改消息表。
-- =============================================================================

CREATE TABLE IF NOT EXISTS quantpf_research_cninfo_pdf_archive_lock (
    lock_name    VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '锁名',
    owner        VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '持有者（UUID/实例标识）',
    locked_until DATETIME(3) NULL COMMENT '租约到期时间（UTC）；NULL 或已过期表示可抢',
    update_time  DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)) COMMENT '更新时间（UTC）',
    PRIMARY KEY (lock_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='巨潮 PDF 归档单实例租约锁';
