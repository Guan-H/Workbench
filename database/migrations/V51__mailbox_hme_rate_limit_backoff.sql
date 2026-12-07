ALTER TABLE mailbox_hme_job
    ADD COLUMN rate_limit_delay_seconds INT NOT NULL DEFAULT 0;
