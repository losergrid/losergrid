-- Reverse lookup of tenant applications by app_id (used by /management/apps/{id}/reindex).
CREATE TABLE IF NOT EXISTS apps_by_id (
  app_id     uuid,
  org_name   text,
  app_name   text,
  created_at timestamp,
  PRIMARY KEY (app_id)
);

-- Tracks distinct collections per application so streaming re-indexes can scan collection_members.
CREATE TABLE IF NOT EXISTS app_collections (
  app_id     uuid,
  collection text,
  PRIMARY KEY (app_id, collection)
);
