ALTER TABLE mailbox_monitor
    ADD COLUMN selected_only BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE mailbox_account
    ADD COLUMN monitor_selected BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE mailbox_account a
JOIN mailbox_monitor m ON m.owner_id = a.owner_id AND m.focused_account_id = a.id
SET a.monitor_selected = TRUE;

UPDATE mailbox_monitor
SET selected_only = TRUE
WHERE focused_account_id IS NOT NULL;
