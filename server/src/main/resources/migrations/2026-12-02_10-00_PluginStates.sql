-- Which plugins admins turned on or off for when Kijkbuis starts, by plugin ID. Plugins without a row are on if they're
-- built in, and off otherwise.
CREATE TABLE plugin_states (
    plugin_id VARCHAR(32) PRIMARY KEY NOT NULL,
    enabled BOOLEAN NOT NULL
);
