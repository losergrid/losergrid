-- Phase 5: OAuth 2.0 credentials, tokens and path-based RBAC.

-- Management (admin) users. password_hash is Argon2id in PHC format.
CREATE TABLE IF NOT EXISTS admin_users (
  username      text,
  user_id       uuid,
  email         text,
  name          text,
  password_hash text,
  sysadmin      boolean,
  created_at    timestamp,
  PRIMARY KEY (username)
);

-- Admin membership of organizations, in both directions.
CREATE TABLE IF NOT EXISTS org_admins (
  org_name   text,
  username   text,
  added_at   timestamp,
  PRIMARY KEY ((org_name), username)
);

CREATE TABLE IF NOT EXISTS admin_orgs (
  username text,
  org_name text,
  PRIMARY KEY ((username), org_name)
);

-- OAuth client credentials for an organization or an application.
-- secret_hash is the SHA-256 of a 256-bit random secret; the secret itself is never stored.
CREATE TABLE IF NOT EXISTS client_credentials (
  client_id   text,
  secret_hash text,
  owner_type  text,
  org_name    text,
  app_id      uuid,
  created_at  timestamp,
  PRIMARY KEY (client_id)
);

-- Client IDs per owner ('org:<name>' or 'app:<uuid>'), so credentials can be rotated.
CREATE TABLE IF NOT EXISTS client_credentials_by_owner (
  owner_key text,
  client_id text,
  PRIMARY KEY ((owner_key), client_id)
);

-- App user passwords (Argon2id), kept out of the entity JSON payload.
CREATE TABLE IF NOT EXISTS user_credentials (
  app_id        uuid,
  user_id       timeuuid,
  password_hash text,
  updated_at    timestamp,
  PRIMARY KEY ((app_id, user_id))
);

-- Refresh tokens, keyed by the SHA-256 of the opaque token. Rows are written with USING TTL.
CREATE TABLE IF NOT EXISTS refresh_tokens (
  token_hash   text,
  token_type   text,
  subject_id   text,
  username     text,
  org_name     text,
  app_id       uuid,
  issued_at    timestamp,
  PRIMARY KEY (token_hash)
);

-- Revoked access-token IDs (jti). Rows expire with USING TTL when the token would have expired.
CREATE TABLE IF NOT EXISTS revoked_tokens (
  jti        text,
  revoked_at timestamp,
  PRIMARY KEY (jti)
);

-- Marks an application whose built-in roles (admin, default, guest) have been created.
CREATE TABLE IF NOT EXISTS app_rbac (
  app_id    uuid,
  seeded_at timestamp,
  PRIMARY KEY (app_id)
);

-- Path permissions granted to a role.
CREATE TABLE IF NOT EXISTS role_permissions (
  app_id     uuid,
  role_name  text,
  permission text,
  PRIMARY KEY ((app_id, role_name), permission)
);

-- Per-user permission grants that add to the user's roles.
CREATE TABLE IF NOT EXISTS user_permissions (
  app_id     uuid,
  user_id    timeuuid,
  permission text,
  PRIMARY KEY ((app_id, user_id), permission)
);

-- Role assignment to users, in both directions.
CREATE TABLE IF NOT EXISTS user_roles (
  app_id    uuid,
  user_id   timeuuid,
  role_name text,
  PRIMARY KEY ((app_id, user_id), role_name)
);

CREATE TABLE IF NOT EXISTS role_users (
  app_id    uuid,
  role_name text,
  user_id   timeuuid,
  PRIMARY KEY ((app_id, role_name), user_id)
);

-- Role assignment to groups, in both directions. Group members inherit these roles.
CREATE TABLE IF NOT EXISTS group_roles (
  app_id    uuid,
  group_id  timeuuid,
  role_name text,
  PRIMARY KEY ((app_id, group_id), role_name)
);

CREATE TABLE IF NOT EXISTS role_groups (
  app_id    uuid,
  role_name text,
  group_id  timeuuid,
  PRIMARY KEY ((app_id, role_name), group_id)
);

-- Group membership, in both directions.
CREATE TABLE IF NOT EXISTS group_users (
  app_id   uuid,
  group_id timeuuid,
  user_id  timeuuid,
  PRIMARY KEY ((app_id, group_id), user_id)
);

CREATE TABLE IF NOT EXISTS user_groups (
  app_id   uuid,
  user_id  timeuuid,
  group_id timeuuid,
  PRIMARY KEY ((app_id, user_id), group_id)
);
