CREATE TABLE mailbox_hme_export_receipt (
    owner_id TINYINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    selection_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contents MEDIUMTEXT CHARACTER SET ascii NULL,
    PRIMARY KEY (owner_id, request_id),
    CONSTRAINT mailbox_hme_export_owner FOREIGN KEY (owner_id) REFERENCES account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
