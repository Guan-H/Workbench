CREATE TABLE mailbox_hme_connection (
    owner_id TINYINT PRIMARY KEY,
    mailbox_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    region VARCHAR(6) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    apple_identity VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    apple_partition VARCHAR(4) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    credential VARBINARY(16432) NOT NULL,
    needs_auth BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT mailbox_hme_connection_owner FOREIGN KEY (owner_id) REFERENCES account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE mailbox_hme_job (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_id TINYINT NOT NULL,
    mailbox_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    apple_identity VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    region VARCHAR(6) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    label VARCHAR(64) NOT NULL,
    requested_count SMALLINT UNSIGNED NOT NULL,
    completed_count SMALLINT UNSIGNED NOT NULL DEFAULT 0,
    state VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'queued',
    error VARCHAR(25) CHARACTER SET ascii COLLATE ascii_bin NULL,
    candidate VARCHAR(254) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reserve_started BOOLEAN NOT NULL DEFAULT FALSE,
    failures SMALLINT UNSIGNED NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    lease_until DATETIME(6) NULL,
    lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    CONSTRAINT mailbox_hme_job_owner FOREIGN KEY (owner_id) REFERENCES account(id),
    INDEX mailbox_hme_due (state, next_attempt_at, lease_until),
    INDEX mailbox_hme_owner (owner_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE mailbox_hme_address (
    owner_id TINYINT NOT NULL,
    address VARCHAR(254) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    mailbox_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    job_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    PRIMARY KEY (owner_id, address),
    INDEX mailbox_hme_by_mailbox (owner_id, mailbox_id, created_at),
    CONSTRAINT mailbox_hme_address_job FOREIGN KEY (job_id) REFERENCES mailbox_hme_job(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
