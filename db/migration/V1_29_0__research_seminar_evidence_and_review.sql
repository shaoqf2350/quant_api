-- Existing feature rows remain unlinked and are not accepted as authorized seminar evidence.
ALTER TABLE quantpf_quant_feature_snapshot
    ADD COLUMN source_interface_id BIGINT NULL COMMENT '采集来源接口（研讨用途门禁；未登记时不允许）' AFTER source_snapshot_id,
    ADD CONSTRAINT fk_qfs_source_interface FOREIGN KEY (source_interface_id) REFERENCES quantpf_data_source_interface (pk_id);

-- Keep the human decision separate from upload/content validation. Legacy rows have no recorded decision.
ALTER TABLE quantpf_research_seminar_artifact
    ADD COLUMN human_review_state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    ADD CONSTRAINT ck_rsa_human_review CHECK (human_review_state IN ('PENDING','APPROVED','REJECTED') AND (kind='BRIEF' OR human_review_state='PENDING'));

-- A role administrator can grant human review separately from viewing and downloading.
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, menu_type, perms, icon, create_time, remark)
VALUES (1761400000000002813, '审核研讨简报', 1761400000000002800, 13, '', '', 'F',
        'quant:research:seminar:result:review', '#', UTC_TIMESTAMP(), '仅审核 AI 简报，不自动发布或升级为事实');
