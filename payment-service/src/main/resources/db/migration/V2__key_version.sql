-- Goes up when the provider will only repeat an old error for a key, and nothing happened, so a new key is safe.
ALTER TABLE payment ADD COLUMN key_version integer NOT NULL DEFAULT 0;
