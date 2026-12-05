-- Separate author-granted external model use from publication/quality flags.
CREATE TABLE quantpf_research_message_external_authorization (
    pk_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    task_id BIGINT NOT NULL,
    model_provider VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    allowed_uses VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Comma-separated explicitly approved uses, includes MODEL_RESEARCH',
    authorization_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    reviewed_by BIGINT NULL,
    reviewed_at DATETIME(3) NULL,
    expires_at DATETIME(3) NOT NULL,
    create_by BIGINT NOT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT (UTC_TIMESTAMP(3)),
    PRIMARY KEY(pk_id),
    KEY idx_rmxa_scope(message_id,version_no,task_id,model_provider,authorization_status),
    CONSTRAINT fk_rmxa_message FOREIGN KEY(message_id) REFERENCES quantpf_research_message(pk_id),
    CONSTRAINT fk_rmxa_version FOREIGN KEY(message_id,version_no) REFERENCES quantpf_research_message_version(message_id,version_no),
    CONSTRAINT fk_rmxa_task FOREIGN KEY(task_id) REFERENCES quantpf_research_seminar_task(pk_id),
    CONSTRAINT ck_rmxa_provider CHECK(CHAR_LENGTH(TRIM(model_provider)) BETWEEN 1 AND 64),
    CONSTRAINT ck_rmxa_uses CHECK(FIND_IN_SET('MODEL_RESEARCH',REPLACE(allowed_uses,' ',''))>0),
    CONSTRAINT ck_rmxa_status CHECK(authorization_status IN ('PENDING','AUTHORIZED','REVOKED','EXPIRED')),
    CONSTRAINT ck_rmxa_review CHECK((authorization_status='PENDING' AND reviewed_by IS NULL AND reviewed_at IS NULL) OR
      (authorization_status<>'PENDING' AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL))
) ENGINE=InnoDB COMMENT='消息作者针对具体任务/版本/接收模型的可撤销外发许可';
