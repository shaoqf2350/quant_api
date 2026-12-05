-- Complete the grant schema without changing V1.32 or enabling any market capability.
-- Existing tasks and snapshots must not acquire external authorization during upgrade.
ALTER TABLE quantpf_research_seminar_task
    ADD COLUMN external_research_allowed TINYINT(1) NOT NULL DEFAULT 0 COMMENT 'Explicit task-level external research approval',
    ADD CONSTRAINT ck_rst_external_research_allowed CHECK (external_research_allowed IN (0,1));

ALTER TABLE quantpf_research_seminar_snapshot
    ADD COLUMN external_grant_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN grant_environment VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN grant_provider VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN grant_principal VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN grant_expires_at DATETIME(3) NULL COMMENT 'External grant expiry in UTC',
    ADD CONSTRAINT ck_rsnp_external_grant CHECK (
        (external_grant_id IS NULL AND grant_environment IS NULL AND grant_provider IS NULL
            AND grant_principal IS NULL AND grant_expires_at IS NULL)
        OR (external_grant_id IS NOT NULL AND CHAR_LENGTH(TRIM(external_grant_id)) > 0
            AND grant_environment IS NOT NULL AND CHAR_LENGTH(TRIM(grant_environment)) > 0
            AND grant_provider IS NOT NULL AND CHAR_LENGTH(TRIM(grant_provider)) > 0
            AND grant_principal IS NOT NULL AND CHAR_LENGTH(TRIM(grant_principal)) > 0
            AND grant_expires_at IS NOT NULL)
    );
