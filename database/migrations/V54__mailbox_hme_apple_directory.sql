CREATE TABLE mailbox_hme_apple_address (
    owner_id TINYINT NOT NULL,
    apple_identity VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    anonymous_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    address VARCHAR(254) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    label VARCHAR(256) NOT NULL,
    note VARCHAR(1024) NOT NULL,
    forward_to VARCHAR(254) NOT NULL,
    created_at_ms BIGINT NULL,
    state VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (owner_id, apple_identity, anonymous_id),
    INDEX mailbox_hme_apple_by_address (owner_id, address, state),
    CONSTRAINT mailbox_hme_apple_owner FOREIGN KEY (owner_id) REFERENCES account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
