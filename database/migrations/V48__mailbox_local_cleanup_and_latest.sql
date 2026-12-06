ALTER TABLE mailbox_account
    ADD COLUMN backfill_latest BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN local_cleared_at DATETIME(6) NULL;
