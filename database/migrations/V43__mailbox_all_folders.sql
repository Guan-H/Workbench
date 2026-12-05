ALTER TABLE mailbox_account
    ADD COLUMN sync_all_folders BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN include_folder_history BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN folder_discovery_error VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL,
    MODIFY COLUMN spam_folder VARCHAR(700) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL;

ALTER TABLE mailbox_message
    MODIFY COLUMN remote_folder VARCHAR(700) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'INBOX';

CREATE TABLE mailbox_folder_cursor (
    mailbox_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    remote_folder VARCHAR(700) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    uid_validity BIGINT NULL,
    last_uid BIGINT NULL,
    error_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL,
    PRIMARY KEY (mailbox_id, remote_folder),
    CONSTRAINT mailbox_folder_account FOREIGN KEY (mailbox_id) REFERENCES mailbox_account(id) ON DELETE CASCADE
) ENGINE=InnoDB;
