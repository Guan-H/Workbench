ALTER TABLE mailbox_hme_connection
    ADD COLUMN id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN display_name VARCHAR(64) NOT NULL DEFAULT '',
    ADD COLUMN created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6));

UPDATE mailbox_hme_connection SET id = UUID() WHERE id IS NULL;

ALTER TABLE mailbox_hme_connection
    DROP PRIMARY KEY,
    MODIFY COLUMN id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ADD PRIMARY KEY (owner_id, apple_identity),
    ADD CONSTRAINT mailbox_hme_connection_id UNIQUE (id),
    ADD INDEX mailbox_hme_connection_order (owner_id, created_at, id);

ALTER TABLE mailbox_hme_job
    ADD INDEX mailbox_hme_job_apple (owner_id, apple_identity, created_at DESC, id DESC);
