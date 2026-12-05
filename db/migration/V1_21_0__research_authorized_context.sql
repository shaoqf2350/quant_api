-- Immutable source payload remains separate from AI output. Existing rows are not fabricated.
ALTER TABLE quantpf_data_raw_snapshot
    ADD COLUMN raw_content MEDIUMTEXT NULL COMMENT 'Authorized source text, never AI generated';
CREATE TABLE IF NOT EXISTS quantpf_research_context (
    pk_id BIGINT NOT NULL,
    research_task_id BIGINT NOT NULL,
    as_of_time DATETIME NOT NULL,
    payload MEDIUMTEXT NOT NULL,
    content_hash CHAR(64) NOT NULL,
    create_by BIGINT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_by BIGINT NULL,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    remark VARCHAR(500) NULL,
    PRIMARY KEY(pk_id),
    UNIQUE KEY uk_context_task(research_task_id),
    CONSTRAINT fk_context_task FOREIGN KEY(research_task_id) REFERENCES quantpf_research_task(pk_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
