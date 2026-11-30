-- Logging in counts as being seen too, so the last login is a fine starting point. It can be a minute behind, see
-- UserManager.
ALTER TABLE users RENAME COLUMN last_login_at TO last_seen_at;
