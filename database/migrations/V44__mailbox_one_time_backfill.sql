ALTER TABLE mailbox_account
    ADD COLUMN backfill_state VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN backfill_error VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD INDEX mailbox_account_backfill (backfill_state);

CREATE TABLE mailbox_backfill_folder (
    mailbox_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    remote_folder VARCHAR(700) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    source VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    uid_validity BIGINT NOT NULL,
    last_uid BIGINT NOT NULL DEFAULT 0,
    target_uid BIGINT NOT NULL,
    PRIMARY KEY (mailbox_id, remote_folder),
    CONSTRAINT mailbox_backfill_account FOREIGN KEY (mailbox_id) REFERENCES mailbox_account(id) ON DELETE CASCADE
) ENGINE=InnoDB;
