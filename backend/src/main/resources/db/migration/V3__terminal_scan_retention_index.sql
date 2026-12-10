CREATE INDEX scans_repository_retention ON scans (repository_key, finished_at DESC, id DESC)
    WHERE finished_at IS NOT NULL;
