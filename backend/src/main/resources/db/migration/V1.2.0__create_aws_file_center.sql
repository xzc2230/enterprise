CREATE TABLE tb_aws_storage_config (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    first_bound_at TIMESTAMP(6) NULL,
    config_version BIGINT NOT NULL DEFAULT 0,
    verified_account_id CHAR(12),
    provider ENUM('AWS_S3') NOT NULL DEFAULT 'AWS_S3',
    region VARCHAR(64) NOT NULL,
    bucket VARCHAR(255) NOT NULL,
    endpoint VARCHAR(1024),
    access_key_ciphertext TEXT NOT NULL,
    secret_key_ciphertext TEXT NOT NULL,
    kms_key_id VARCHAR(512),
    path_style_access BOOLEAN NOT NULL DEFAULT FALSE,
    status ENUM('ENABLED','DISABLED') NOT NULL DEFAULT 'ENABLED',
    last_test_time TIMESTAMP(6) NULL,
    last_test_result VARCHAR(512),
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_storage_project (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    merchant_no VARCHAR(32) NOT NULL,
    project_code VARCHAR(64) NOT NULL,
    project_name VARCHAR(128) NOT NULL,
    storage_config_id BIGINT NOT NULL,
    binding_version BIGINT NOT NULL DEFAULT 0,
    root_prefix VARCHAR(512) NOT NULL,
    currency CHAR(3) NOT NULL,
    status ENUM('ENABLED','DISABLED') NOT NULL DEFAULT 'ENABLED',
    legacy_default BOOLEAN NOT NULL DEFAULT FALSE,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    legacy_merchant VARCHAR(32) GENERATED ALWAYS AS (IF(legacy_default, merchant_no, NULL)) STORED,
    UNIQUE KEY uq_project_code (merchant_no, project_code),
    UNIQUE KEY uq_project_legacy (legacy_merchant),
    UNIQUE KEY uq_project_merchant (id, merchant_no),
    FOREIGN KEY (merchant_no) REFERENCES tb_version_merchant (merchant_no),
    FOREIGN KEY (storage_config_id) REFERENCES tb_aws_storage_config (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_file_operation_task (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    merchant_no VARCHAR(32) NOT NULL,
    project_id BIGINT NOT NULL,
    task_type VARCHAR(40) NOT NULL,
    operation VARCHAR(96) COLLATE utf8mb4_bin NOT NULL,
    subject_id VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    business_id BIGINT,
    key_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload JSON NOT NULL,
    status ENUM('PENDING','RUNNING','RETRY','SUCCEEDED','ALERT') NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    claim_version BIGINT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP(6) NULL,
    lease_until TIMESTAMP(6) NULL,
    error_summary VARCHAR(512),
    result JSON,
    occurred_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    effective_month DATE,
    currency CHAR(3),
    upload_session_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    part_number INT,
    attempt_id VARCHAR(128) COLLATE utf8mb4_bin,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_task_idempotency (subject_id, project_id, operation, key_hash),
    UNIQUE KEY uq_task_project_type (project_id, id, task_type),
    UNIQUE KEY uq_currency_effective_month (project_id, effective_month),
    UNIQUE KEY uq_upload_event (project_id, upload_session_hash, part_number, attempt_id),
    UNIQUE KEY uq_running_migration ((CASE WHEN task_type = 'STORAGE_MIGRATE' AND status = 'RUNNING' THEN project_id END)),
    KEY ix_project_migration (project_id, task_type, status),
    KEY ix_task_due (status, next_retry_at, id),
    KEY ix_task_lease (status, lease_until, id),
    CHECK (attempts >= 0 AND claim_version >= 0),
    CHECK (status <> 'RUNNING' OR lease_until IS NOT NULL),
    CHECK (subject_id REGEXP '^(user:[1-9][0-9]*|service:.+)$'),
    CHECK (key_hash REGEXP '^[0-9a-f]{64}$' AND payload_hash REGEXP '^[0-9a-f]{64}$'),
    -- Nullable dimensions keep currency and upload-event keys independent of request idempotency.
    CHECK (
        (task_type = 'CURRENCY_CHANGE' AND effective_month IS NOT NULL
            AND DAYOFMONTH(effective_month) = 1 AND currency IS NOT NULL)
        OR (task_type <> 'CURRENCY_CHANGE' AND effective_month IS NULL AND currency IS NULL)
    ),
    CHECK (
        (task_type = 'UPLOAD_EVENT' AND upload_session_hash IS NOT NULL
            AND part_number IS NOT NULL AND part_number BETWEEN 0 AND 10000 AND attempt_id IS NOT NULL)
        OR (task_type <> 'UPLOAD_EVENT' AND upload_session_hash IS NULL AND part_number IS NULL AND attempt_id IS NULL)
    ),
    FOREIGN KEY (project_id, merchant_no) REFERENCES tb_storage_project (id, merchant_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_file_folder (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    parent_id BIGINT,
    folder_name VARCHAR(255) NOT NULL,
    path_cache TEXT NOT NULL,
    depth INT NOT NULL,
    status ENUM('ACTIVE','RECYCLED','DELETED') NOT NULL,
    recycled_at TIMESTAMP(6) NULL,
    purge_after TIMESTAMP(6) NULL,
    recycle_batch_id BIGINT,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    active_parent BIGINT GENERATED ALWAYS AS (IF(status = 'ACTIVE', COALESCE(parent_id, 0), NULL)) STORED,
    batch_task_type VARCHAR(40) GENERATED ALWAYS AS ('RECYCLE') STORED,
    active_name VARCHAR(255) GENERATED ALWAYS AS (IF(status = 'ACTIVE', folder_name, NULL)) STORED,
    root_project BIGINT GENERATED ALWAYS AS (IF(parent_id IS NULL, project_id, NULL)) STORED,
    UNIQUE KEY uq_folder_active_name (project_id, active_parent, active_name),
    UNIQUE KEY uq_folder_root (root_project),
    UNIQUE KEY uq_folder_project_id (project_id, id),
    KEY ix_folder_listing (project_id, parent_id, status),
    KEY ix_folder_batch (project_id, recycle_batch_id, status),
    CHECK (depth >= 0),
    CHECK (status <> 'RECYCLED' OR (recycle_batch_id IS NOT NULL AND recycled_at IS NOT NULL AND purge_after IS NOT NULL)),
    FOREIGN KEY (project_id) REFERENCES tb_storage_project (id),
    FOREIGN KEY (project_id, parent_id) REFERENCES tb_file_folder (project_id, id),
    FOREIGN KEY (project_id, recycle_batch_id, batch_task_type) REFERENCES tb_file_operation_task (project_id, id, task_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_file_object (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    folder_id BIGINT NOT NULL,
    storage_config_id BIGINT NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    object_key VARCHAR(512) COLLATE utf8mb4_bin,
    origin ENUM('S3','EXTERNAL') NOT NULL,
    external_url TEXT,
    content_type VARCHAR(255),
    extension VARCHAR(64),
    size_bytes BIGINT,
    etag VARCHAR(256),
    md5 CHAR(32),
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    status ENUM('UPLOADING','AVAILABLE','RECYCLED','DELETING','DELETED','FAILED') NOT NULL,
    failure_kind ENUM('UPLOAD','RECONCILIATION'),
    recycled_at TIMESTAMP(6) NULL,
    purge_after TIMESTAMP(6) NULL,
    recycle_batch_id BIGINT,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    -- Reconciliation preserves a missing file's name. A terminated upload releases its reservation.
    active_name VARCHAR(255) GENERATED ALWAYS AS (
        IF(status IN ('UPLOADING','AVAILABLE') OR (status = 'FAILED' AND failure_kind = 'RECONCILIATION'),
           display_name, NULL)
    ) STORED,
    batch_task_type VARCHAR(40) GENERATED ALWAYS AS ('RECYCLE') STORED,
    UNIQUE KEY uq_file_key (storage_config_id, object_key),
    UNIQUE KEY uq_file_active_name (project_id, folder_id, active_name),
    UNIQUE KEY uq_file_project_id (project_id, id),
    KEY ix_file_listing (project_id, folder_id, status),
    KEY ix_file_purge (status, purge_after, id),
    KEY ix_file_batch (project_id, recycle_batch_id, status),
    CHECK (
        (origin = 'EXTERNAL' AND object_key IS NULL AND external_url IS NOT NULL)
        OR (origin = 'S3' AND object_key IS NOT NULL AND external_url IS NULL
            AND size_bytes IS NOT NULL AND sha256 IS NOT NULL)
    ),
    CHECK (size_bytes >= 0),
    CHECK (sha256 IS NULL OR sha256 REGEXP '^[0-9a-f]{64}$'),
    CHECK ((status = 'FAILED') = (failure_kind IS NOT NULL)),
    CHECK (status <> 'RECYCLED' OR (recycle_batch_id IS NOT NULL AND recycled_at IS NOT NULL AND purge_after IS NOT NULL)),
    FOREIGN KEY (storage_config_id) REFERENCES tb_aws_storage_config (id),
    FOREIGN KEY (project_id, folder_id) REFERENCES tb_file_folder (project_id, id),
    FOREIGN KEY (project_id, recycle_batch_id, batch_task_type) REFERENCES tb_file_operation_task (project_id, id, task_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_version_release (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    release_no VARCHAR(64) NOT NULL,
    project_id BIGINT NOT NULL,
    merchant_no VARCHAR(32) NOT NULL,
    platform VARCHAR(16) NOT NULL,
    channel VARCHAR(32) NOT NULL,
    release_type ENUM('package','hot') NOT NULL,
    version VARCHAR(32) NOT NULL,
    min_version VARCHAR(32),
    force_update BOOLEAN NOT NULL DEFAULT FALSE,
    redirect_to_store BOOLEAN NOT NULL DEFAULT FALSE,
    title VARCHAR(128),
    content TEXT,
    status ENUM('DRAFT','PUBLISHED','OFFLINE') NOT NULL,
    publish_time TIMESTAMP(6) NULL,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    published_slot TINYINT GENERATED ALWAYS AS (IF(status = 'PUBLISHED', 1, NULL)) STORED,
    UNIQUE KEY uq_release_no (release_no),
    UNIQUE KEY uq_release_published (project_id, platform, channel, release_type, published_slot),
    UNIQUE KEY uq_release_project_id (project_id, id),
    KEY ix_release_dimension (project_id, platform, channel, release_type, status),
    FOREIGN KEY (project_id, merchant_no) REFERENCES tb_storage_project (id, merchant_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_version_release_file (
    release_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    file_role ENUM('PACKAGE','MANIFEST','RESOURCE','ATTACHMENT') NOT NULL,
    project_id BIGINT NOT NULL,
    sort_order INT NOT NULL,
    required_flag BOOLEAN NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    unlinked_at TIMESTAMP(6) NULL,
    unlinked_by VARCHAR(128),
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CHECK ((unlinked_at IS NULL) = (unlinked_by IS NULL)),
    CHECK (active OR unlinked_at IS NOT NULL),
    PRIMARY KEY (release_id, file_id, file_role),
    KEY ix_release_file_reverse (file_id, release_id),
    FOREIGN KEY (project_id, release_id) REFERENCES tb_version_release (project_id, id),
    FOREIGN KEY (project_id, file_id) REFERENCES tb_file_object (project_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_download_record (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    request_id VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    token_id VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    merchant_no VARCHAR(32) NOT NULL,
    project_id BIGINT NOT NULL,
    release_id BIGINT,
    file_id BIGINT NOT NULL,
    size_bytes BIGINT NOT NULL,
    client_ip_hash CHAR(64) CHARACTER SET ascii,
    user_agent_hash CHAR(64) CHARACTER SET ascii,
    status ENUM('REDIRECTED') NOT NULL,
    redirect_time TIMESTAMP(6) NOT NULL,
    request_date DATE NOT NULL,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_download_request (request_id),
    KEY ix_download_date (project_id, request_date, status),
    CHECK (size_bytes >= 0),
    FOREIGN KEY (project_id, merchant_no) REFERENCES tb_storage_project (id, merchant_no),
    FOREIGN KEY (project_id, release_id) REFERENCES tb_version_release (project_id, id),
    FOREIGN KEY (project_id, file_id) REFERENCES tb_file_object (project_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_billing_price_rule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    region VARCHAR(64) NOT NULL,
    item ENUM('STORAGE_GB_DAY','UPLOAD_REQUEST','DOWNLOAD_REQUEST','DOWNLOAD_GB') NOT NULL,
    currency CHAR(3) NOT NULL,
    effective_from DATE NOT NULL,
    effective_to DATE,
    unit_size DECIMAL(20,8) NOT NULL,
    unit_price DECIMAL(20,8) NOT NULL,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_price_effective (region, item, currency, effective_from),
    CHECK (effective_to IS NULL OR effective_to > effective_from),
    CHECK (unit_size > 0 AND unit_price >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_usage_daily (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    usage_date DATE NOT NULL,
    usage_type ENUM('STORAGE_GB_DAY','UPLOAD_REQUEST','DOWNLOAD_REQUEST','DOWNLOAD_GB') NOT NULL,
    raw_quantity BIGINT NOT NULL,
    quantity DECIMAL(32,12) NOT NULL,
    unit VARCHAR(32) NOT NULL,
    currency CHAR(3) NOT NULL,
    price_rule_id BIGINT NOT NULL,
    unit_size_snapshot DECIMAL(20,8) NOT NULL,
    unit_price_snapshot DECIMAL(20,8) NOT NULL,
    snapshot_time TIMESTAMP(6) NOT NULL,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_usage_daily (project_id, usage_date, usage_type),
    KEY ix_usage_date (usage_date, project_id),
    CHECK (raw_quantity >= 0 AND quantity >= 0 AND unit_size_snapshot > 0 AND unit_price_snapshot >= 0),
    FOREIGN KEY (project_id) REFERENCES tb_storage_project (id),
    FOREIGN KEY (price_rule_id) REFERENCES tb_billing_price_rule (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_project_bill (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    period_type ENUM('DAY','MONTH') NOT NULL,
    period_start DATE NOT NULL,
    period_end DATE NOT NULL,
    currency CHAR(3) NOT NULL,
    status ENUM('OPEN','CALCULATED','FROZEN') NOT NULL,
    total_amount DECIMAL(20,8) NOT NULL,
    calculated_at TIMESTAMP(6) NULL,
    frozen_at TIMESTAMP(6) NULL,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_bill_period (project_id, period_type, period_start, period_end),
    KEY ix_bill_period (period_start, period_end, status),
    CHECK (
        (period_type = 'DAY' AND period_end = DATE_ADD(period_start, INTERVAL 1 DAY))
        OR (period_type = 'MONTH' AND DAYOFMONTH(period_start) = 1
            AND period_end = DATE_ADD(period_start, INTERVAL 1 MONTH))
    ),
    CHECK ((status = 'FROZEN') = (frozen_at IS NOT NULL)),
    FOREIGN KEY (project_id) REFERENCES tb_storage_project (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_project_bill_detail (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    bill_id BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    item ENUM('STORAGE_GB_DAY','UPLOAD_REQUEST','DOWNLOAD_REQUEST','DOWNLOAD_GB') NOT NULL,
    raw_quantity BIGINT NOT NULL,
    unit VARCHAR(32) NOT NULL,
    unit_size DECIMAL(20,8) NOT NULL,
    unit_price DECIMAL(20,8) NOT NULL,
    amount DECIMAL(20,8) NOT NULL,
    price_rule_id BIGINT NOT NULL,
    entry_kind ENUM('BASE','ADJUSTMENT') NOT NULL,
    adjustment_key VARCHAR(128) COLLATE utf8mb4_bin,
    line_no INT,
    source_detail_id BIGINT,
    adjustment_reason VARCHAR(512),
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    base_slot TINYINT GENERATED ALWAYS AS (IF(entry_kind = 'BASE', 1, NULL)) STORED,
    UNIQUE KEY uq_bill_base (bill_id, item, price_rule_id, base_slot),
    UNIQUE KEY uq_bill_adjustment (adjustment_key, line_no),
    UNIQUE KEY uq_bill_detail_id (bill_id, id),
    CHECK (unit_size > 0 AND unit_price >= 0),
    CHECK (
        (entry_kind = 'BASE' AND adjustment_key IS NULL AND line_no IS NULL
            AND source_detail_id IS NULL AND adjustment_reason IS NULL)
        OR (entry_kind = 'ADJUSTMENT' AND adjustment_key IS NOT NULL AND line_no IS NOT NULL AND line_no > 0
            AND source_detail_id IS NOT NULL AND adjustment_reason IS NOT NULL
            AND CHAR_LENGTH(TRIM(adjustment_reason)) > 0)
    ),
    FOREIGN KEY (bill_id) REFERENCES tb_project_bill (id),
    FOREIGN KEY (price_rule_id) REFERENCES tb_billing_price_rule (id),
    FOREIGN KEY (bill_id, source_detail_id) REFERENCES tb_project_bill_detail (bill_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
