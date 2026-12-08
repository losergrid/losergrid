-- Organizations (top-level tenants) created via /management/organizations.
-- Kept separate from `tenants` so an org can exist before its first app.
CREATE TABLE IF NOT EXISTS organizations (
  org_name   text,
  org_id     uuid,
  created_at timestamp,
  PRIMARY KEY (org_name)
);
