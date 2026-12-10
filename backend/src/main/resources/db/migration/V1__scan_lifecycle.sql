CREATE TABLE scans (
    id uuid PRIMARY KEY,
    repository_key text NOT NULL,
    public_verified boolean NOT NULL DEFAULT false,
    commit_sha char(40) CHECK (commit_sha IS NULL OR (commit_sha ~ '^[0-9a-f]{40}$' AND public_verified)),
    tree_sha char(40) CHECK (tree_sha IS NULL OR (tree_sha ~ '^[0-9a-f]{40}$' AND commit_sha IS NOT NULL)),
    state text NOT NULL CHECK (state IN ('accepted', 'running', 'completed', 'partial', 'failed', 'rejected')),
    accepted_at timestamptz NOT NULL,
    deadline_at timestamptz NOT NULL,
    started_at timestamptz,
    finished_at timestamptz,
    reason_code text,
    ruleset_version text NOT NULL,
    policy_version text NOT NULL,
    score smallint CHECK (score BETWEEN 0 AND 100),
    scope jsonb,
    score_breakdown jsonb,
    CHECK ((finished_at IS NULL) = (state IN ('accepted', 'running'))),
    CHECK (deadline_at > accepted_at)
);

CREATE TABLE scan_checks (
    scan_id uuid REFERENCES scans (id) ON DELETE CASCADE,
    check_id text,
    outcome text NOT NULL CHECK (outcome IN ('completed', 'partial', 'skipped', 'failed')),
    reason_codes text[] NOT NULL DEFAULT '{}',
    counts jsonb NOT NULL DEFAULT '{}',
    PRIMARY KEY (scan_id, check_id)
);

CREATE TABLE findings (
    scan_id uuid,
    check_id text NOT NULL,
    finding_key text,
    rule_id text NOT NULL,
    severity text NOT NULL CHECK (severity IN ('high', 'medium', 'low')),
    severity_source text NOT NULL,
    message_code text NOT NULL,
    evidence jsonb NOT NULL,
    PRIMARY KEY (scan_id, finding_key),
    FOREIGN KEY (scan_id, check_id) REFERENCES scan_checks (scan_id, check_id) ON DELETE CASCADE
);

CREATE INDEX scans_public_history ON scans (repository_key, finished_at DESC, id DESC)
    WHERE public_verified AND finished_at IS NOT NULL;
CREATE INDEX scans_active_deadline ON scans (deadline_at) WHERE finished_at IS NULL;
CREATE INDEX scans_retention ON scans (finished_at) WHERE finished_at IS NOT NULL;
