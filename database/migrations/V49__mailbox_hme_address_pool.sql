ALTER TABLE mailbox_hme_address
    ADD COLUMN pool_ready BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN claimed_at DATETIME(6) NULL,
    ADD COLUMN claim_note VARCHAR(160) NULL,
    ADD COLUMN claim_request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT mailbox_hme_claim_request UNIQUE (owner_id, claim_request_id),
    ADD INDEX mailbox_hme_pool_state (owner_id, pool_ready, claimed_at);
