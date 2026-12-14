CREATE TABLE IF NOT EXISTS plans (
    id TEXT PRIMARY KEY NOT NULL,
    goal TEXT NOT NULL,
    start_date TEXT NOT NULL,
    exam_date TEXT NOT NULL CHECK (exam_date > start_date),
    weekday_minutes INTEGER NOT NULL CHECK (weekday_minutes >= 0),
    weekend_minutes INTEGER NOT NULL CHECK (weekend_minutes >= 0),
    preferences_json TEXT NOT NULL,
    version INTEGER NOT NULL CHECK (version >= 1),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS tasks (
    id TEXT PRIMARY KEY NOT NULL,
    plan_id TEXT NOT NULL REFERENCES plans(id),
    title TEXT NOT NULL,
    task_date TEXT NOT NULL,
    estimated_minutes INTEGER NOT NULL CHECK (estimated_minutes > 0),
    source_ref TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'COMPLETED')),
    completed_at TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    CHECK ((status = 'COMPLETED') = (completed_at IS NOT NULL))
);

CREATE TABLE IF NOT EXISTS chat_sessions (
    id TEXT PRIMARY KEY NOT NULL,
    context_json TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS proposals (
    id TEXT PRIMARY KEY NOT NULL,
    session_id TEXT NOT NULL REFERENCES chat_sessions(id),
    plan_id TEXT REFERENCES plans(id),
    kind TEXT NOT NULL CHECK (kind IN ('CREATE', 'UPDATE', 'REPLAN')),
    base_version INTEGER,
    candidate_json TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'APPLIED', 'REJECTED', 'SUPERSEDED')),
    created_at TEXT NOT NULL,
    resolved_at TEXT,
    CHECK ((status = 'PENDING') = (resolved_at IS NULL)),
    CHECK ((kind = 'CREATE' AND base_version IS NULL AND (plan_id IS NULL OR status = 'APPLIED'))
            OR (kind <> 'CREATE' AND plan_id IS NOT NULL AND base_version >= 1 AND base_version IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS tasks_plan_idx ON tasks(plan_id, task_date);
CREATE INDEX IF NOT EXISTS tasks_date_idx ON tasks(task_date);
CREATE INDEX IF NOT EXISTS tasks_status_idx ON tasks(status, task_date);
CREATE INDEX IF NOT EXISTS proposals_session_idx ON proposals(session_id, status);
CREATE INDEX IF NOT EXISTS proposals_status_idx ON proposals(status);
CREATE UNIQUE INDEX IF NOT EXISTS proposals_one_pending_per_session
    ON proposals(session_id) WHERE status = 'PENDING';
