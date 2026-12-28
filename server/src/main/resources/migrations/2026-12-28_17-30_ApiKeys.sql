-- Keys that let scripts use the API as the user who made them. Like sessions, only a hash of each key is stored.
CREATE TABLE api_keys (
    id CHAR(36) PRIMARY KEY NOT NULL,
    user_id CHAR(36) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name VARCHAR(100) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    created_at INTEGER NOT NULL,
    last_used_at INTEGER NULL,
    expires_at INTEGER NULL
);

CREATE INDEX api_keys_user_id ON api_keys (user_id);
