ALTER TABLE tb_file_folder
    ADD COLUMN s3_marker_key VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    ADD COLUMN s3_marker_config_id BIGINT NULL,
    ADD KEY idx_folder_marker_route (project_id, s3_marker_config_id, s3_marker_key);
