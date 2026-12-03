-- Dismiss only the listing entry. Keep upload/cleanup state and audit evidence intact.
ALTER TABLE tb_file_object ADD COLUMN failed_dismissed_at TIMESTAMP(6) NULL;
