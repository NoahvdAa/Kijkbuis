-- Lets users tell their sessions apart. Sessions from before this have no user agent, and as far as Kijkbuis knows
-- weren't used since they started.
ALTER TABLE sessions ADD COLUMN user_agent TEXT NULL;
ALTER TABLE sessions ADD COLUMN last_seen_at INTEGER NOT NULL DEFAULT 0;
UPDATE sessions SET last_seen_at = created_at;
