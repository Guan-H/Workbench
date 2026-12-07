ALTER TABLE mailbox_hme_address
    ADD COLUMN consumed_at DATETIME(6) NULL;

-- Older messages have a stored inbound classification for inbox and junk.
UPDATE mailbox_hme_address a
SET a.consumed_at = (
    SELECT MIN(m.received_at)
    FROM mailbox_message_recipient r
    JOIN mailbox_message m ON m.id = r.message_id AND m.owner_id = r.owner_id
    WHERE r.owner_id = a.owner_id
        AND r.address = CONVERT(a.address USING utf8mb4) COLLATE utf8mb4_bin
        AND m.mailbox_id = a.mailbox_id
        AND m.source_folder IN ('inbox', 'spam')
        AND m.received_at > a.claimed_at
)
WHERE a.claimed_at IS NOT NULL;
