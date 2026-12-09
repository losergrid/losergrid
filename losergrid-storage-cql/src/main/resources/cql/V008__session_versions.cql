-- Session invalidation. One row per principal ('admin:<username>' or 'user:<appId>:<userId>');
-- version is the epoch millisecond of the latest bump. Access and refresh tokens carry the
-- version read when they were issued and stop working once the row holds a higher one.
-- Bumped on password changes, user deletion and revoke-all. A missing row means version 0.
CREATE TABLE IF NOT EXISTS session_versions (
  principal_key text,
  version       bigint,
  PRIMARY KEY (principal_key)
);

-- The session version a refresh token was issued under (null on older rows means 0).
ALTER TABLE refresh_tokens ADD IF NOT EXISTS session_version bigint;
