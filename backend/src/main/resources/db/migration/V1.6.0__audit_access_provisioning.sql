CREATE TABLE sys_access_provision_audit (
    audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    change_ticket VARCHAR(100) NOT NULL,
    actor VARCHAR(100) NOT NULL,
    target_user VARCHAR(64) NOT NULL,
    target_role VARCHAR(100) NOT NULL,
    merchant_scopes JSON NOT NULL,
    permissions JSON NOT NULL,
    action VARCHAR(32) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_access_provision_ticket (change_ticket)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
