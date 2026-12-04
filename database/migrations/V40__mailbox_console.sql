CREATE TABLE mailbox_monitor (
    owner_id TINYINT PRIMARY KEY,
    listening BOOLEAN NOT NULL,
    generation BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT mailbox_monitor_owner FOREIGN KEY (owner_id) REFERENCES account(id)
) ENGINE=InnoDB;

CREATE TABLE mailbox_account (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_id TINYINT NOT NULL,
    provider VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    email VARCHAR(254) COLLATE utf8mb4_bin NOT NULL,
    aliases TEXT NOT NULL,
    credential VARBINARY(4096) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    revision BIGINT NOT NULL DEFAULT 1,
    uid_validity BIGINT NOT NULL,
    last_uid BIGINT NOT NULL,
    last_checked_at DATETIME(6) NULL,
    connection_error VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    CONSTRAINT mailbox_account_owner FOREIGN KEY (owner_id) REFERENCES account(id),
    CONSTRAINT mailbox_account_address UNIQUE (owner_id, provider, email),
    INDEX mailbox_account_enabled (enabled, owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE mailbox_message (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_id TINYINT NOT NULL,
    mailbox_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    uid_validity BIGINT NOT NULL,
    mail_uid BIGINT NOT NULL,
    received_at DATETIME(6) NOT NULL,
    sender VARCHAR(1024) NOT NULL,
    subject VARCHAR(1024) NOT NULL,
    recipient VARCHAR(254) NOT NULL,
    recipients TEXT NOT NULL,
    code CHAR(6) CHARACTER SET ascii COLLATE ascii_bin NULL,
    body MEDIUMTEXT NOT NULL,
    raw_message MEDIUMBLOB NULL,
    detail_status VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    verification_links MEDIUMTEXT NOT NULL,
    CONSTRAINT mailbox_message_owner FOREIGN KEY (owner_id) REFERENCES account(id),
    CONSTRAINT mailbox_message_uid UNIQUE (mailbox_id, uid_validity, mail_uid),
    INDEX mailbox_message_history (owner_id, received_at DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE mailbox_message_recipient (
    owner_id TINYINT NOT NULL,
    message_id BIGINT NOT NULL,
    address VARCHAR(254) COLLATE utf8mb4_bin NOT NULL,
    PRIMARY KEY (owner_id, address, message_id),
    CONSTRAINT mailbox_recipient_message FOREIGN KEY (message_id) REFERENCES mailbox_message(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
