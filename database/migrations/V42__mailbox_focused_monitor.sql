ALTER TABLE mailbox_monitor
    ADD COLUMN focused_account_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL;

ALTER TABLE mailbox_message
    ADD INDEX mailbox_message_account_history (owner_id, mailbox_id, received_at DESC, id DESC);
