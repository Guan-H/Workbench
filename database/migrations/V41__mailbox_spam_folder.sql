ALTER TABLE mailbox_account
    ADD COLUMN watch_spam BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN spam_folder VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    ADD COLUMN spam_uid_validity BIGINT NULL,
    ADD COLUMN spam_last_uid BIGINT NULL,
    ADD COLUMN spam_error VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL;

ALTER TABLE mailbox_message
    ADD COLUMN source_folder VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'inbox',
    ADD COLUMN remote_folder VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'INBOX',
    DROP INDEX mailbox_message_uid,
    ADD CONSTRAINT mailbox_message_uid UNIQUE (mailbox_id, remote_folder, uid_validity, mail_uid);
