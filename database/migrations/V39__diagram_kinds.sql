-- Existing diagram documents retain their tree format and remain in the mind map list.
ALTER TABLE mind_map
    ADD COLUMN kind VARCHAR(12) NOT NULL DEFAULT 'mindmap',
    ADD INDEX mind_map_kind_list (kind, deleted, updated_at, id);
