-- Point-lookup table for idempotent edge creation (LWT) and O(1) deletion by (src, verb, dst).
CREATE TABLE IF NOT EXISTS graph_edges_lookup (
  app_id         uuid,
  src_entity_id  timeuuid,
  edge_type      text,
  dst_entity_id  timeuuid,
  created_id     timeuuid,
  src_collection text,
  dst_collection text,
  PRIMARY KEY ((app_id, src_entity_id, edge_type), dst_entity_id)
) WITH compaction = { 'class': 'UnifiedCompactionStrategy' };

-- Tracks outgoing and incoming edge types per entity for fast cascade cleanup on entity delete.
CREATE TABLE IF NOT EXISTS entity_edge_types (
  app_id    uuid,
  entity_id timeuuid,
  direction text,
  edge_type text,
  PRIMARY KEY ((app_id, entity_id), direction, edge_type)
) WITH compaction = { 'class': 'UnifiedCompactionStrategy' };
