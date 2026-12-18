ALTER TABLE tb_file_folder
    ADD COLUMN s3_prefix VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    ADD UNIQUE KEY uq_folder_s3_prefix (project_id, s3_prefix);
