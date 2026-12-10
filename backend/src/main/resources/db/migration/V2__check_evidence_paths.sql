ALTER TABLE scan_checks ADD COLUMN paths jsonb NOT NULL DEFAULT '[]'
    CHECK (jsonb_typeof(paths) = 'array');
