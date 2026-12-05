-- Tighten the existing-schema task→execution link; references remain non-cascading.
ALTER TABLE quantpf_research_seminar_execution
    ADD CONSTRAINT fk_rse_technical_task FOREIGN KEY (research_task_id) REFERENCES quantpf_research_task (pk_id);

-- Make object identity/content idempotent without conflating per-execution authorization.
-- Index a digest of the entire byte-exact UTF-8 object key, not a lossy prefix.
-- The full VARCHAR(1024) utf8mb4 key exceeds InnoDB's 3072-byte index limit.
ALTER TABLE quantpf_research_seminar_artifact
    ADD UNIQUE KEY uk_rsa_storage_object ((UNHEX(SHA2(CAST(object_key AS BINARY),256))),sha256);

-- Results admitted for human validation start PENDING. Machine byte/schema validation alone is not human approval.
ALTER TABLE quantpf_research_seminar_artifact
    DROP CHECK ck_rsa_review,
    ADD CONSTRAINT ck_rsa_review CHECK (
      (validation_state='PENDING' AND validated_by IS NULL AND validated_at IS NULL AND human_review_state='PENDING') OR
      (validation_state IN ('PASSED','NEEDS_REVIEW','REJECTED') AND validated_by IS NOT NULL AND validated_at IS NOT NULL)
    );
