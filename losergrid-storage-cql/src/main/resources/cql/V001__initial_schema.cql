-- LoserGrid initial schema (Cassandra 5.x).
-- Tables are unqualified; the migrator runs them with the session keyspace set,
-- and creates the keyspace itself so replication can differ between dev and prod.

-- Canonical entity storage: one row per entity, JSON payload in a single column.
CREATE TABLE IF NOT EXISTS entities_by_id (
  app_id       uuid,
  entity_id    timeuuid,
  collection   text,
  unique_name  text,
  version      bigint,
  payload_json text,
  created_at   timestamp,
  modified_at  timestamp,
  PRIMARY KEY ((app_id, entity_id))
) WITH compaction = { 'class': 'UnifiedCompactionStrategy' };

-- Unique keys (name, username, email, path), claimed with LWT (IF NOT EXISTS).
-- key_value is lowercased and normalized.
CREATE TABLE IF NOT EXISTS entities_by_unique_key (
  app_id     uuid,
  collection text,
  key_name   text,
  key_value  text,
  entity_id  timeuuid,
  PRIMARY KEY ((app_id, collection, key_name, key_value))
);

-- Collection membership, bucketed (0..15) to avoid wide-row hotspots.
-- Powers collection scans and streaming full re-indexes.
CREATE TABLE IF NOT EXISTS collection_members (
  app_id     uuid,
  collection text,
  bucket     int,
  entity_id  timeuuid,
  PRIMARY KEY ((app_id, collection, bucket), entity_id)
) WITH CLUSTERING ORDER BY (entity_id DESC)
  AND compaction = { 'class': 'UnifiedCompactionStrategy' };

-- Outgoing graph edges: GET /users/dave/following
CREATE TABLE IF NOT EXISTS graph_edges_out (
  app_id         uuid,
  src_entity_id  timeuuid,
  edge_type      text,
  created_id     timeuuid,
  dst_entity_id  timeuuid,
  dst_collection text,
  PRIMARY KEY ((app_id, src_entity_id, edge_type), created_id, dst_entity_id)
) WITH CLUSTERING ORDER BY (created_id DESC, dst_entity_id ASC)
  AND compaction = { 'class': 'UnifiedCompactionStrategy' };

-- Incoming graph edges: GET /users/alex/connecting/following
CREATE TABLE IF NOT EXISTS graph_edges_in (
  app_id         uuid,
  dst_entity_id  timeuuid,
  edge_type      text,
  created_id     timeuuid,
  src_entity_id  timeuuid,
  src_collection text,
  PRIMARY KEY ((app_id, dst_entity_id, edge_type), created_id, src_entity_id)
) WITH CLUSTERING ORDER BY (created_id DESC, src_entity_id ASC)
  AND compaction = { 'class': 'UnifiedCompactionStrategy' };

-- Tenants (orgs and apps), credentials and role permissions.
-- Cached in API nodes with a short TTL.
CREATE TABLE IF NOT EXISTS tenants (
  org_name      text,
  app_name      text,
  app_id        uuid,
  client_id     text,
  client_secret text,
  roles_perms   map<text, frozen<set<text>>>,
  created_at    timestamp,
  PRIMARY KEY ((org_name), app_name)
);
