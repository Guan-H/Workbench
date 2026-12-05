ALTER TABLE mailbox_account
    ADD COLUMN seen_arrival_id BIGINT NOT NULL DEFAULT 0;

ALTER TABLE mailbox_message
    ADD COLUMN new_arrival BOOLEAN NOT NULL DEFAULT FALSE,
    ADD INDEX mailbox_message_arrival (mailbox_id, new_arrival, id);
