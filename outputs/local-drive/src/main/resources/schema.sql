CREATE TABLE IF NOT EXISTS users (
    username TEXT PRIMARY KEY,
    password_hash TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS entries (
    id TEXT PRIMARY KEY,
    owner TEXT NOT NULL REFERENCES users(username),
    parent TEXT,
    name TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('file', 'folder')),
    bytes INTEGER NOT NULL CHECK (bytes >= 0),
    created INTEGER NOT NULL,
    UNIQUE (owner, id),
    UNIQUE (owner, parent, name),
    FOREIGN KEY (owner, parent) REFERENCES entries(owner, id),
    CHECK (parent IS NOT NULL OR (kind = 'folder' AND name = ''))
);
CREATE UNIQUE INDEX IF NOT EXISTS one_root_per_user ON entries(owner) WHERE parent IS NULL;
