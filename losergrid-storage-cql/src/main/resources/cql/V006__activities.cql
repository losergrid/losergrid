-- Activity streams (Usergrid-compatible activities and feeds).
-- The activity itself is a normal entity in the 'activities' collection (entities_by_id,
-- collection_members, Solr). These two tables only index it for "newest first" reads.
-- activity_id is the activity entity's timeuuid, so CLUSTERING ORDER BY (activity_id DESC) is
-- newest first, and re-writing the same (owner, activity) row is idempotent (fan-out redelivery).

-- Activities posted by (or to) a source: a user ('own activities') or a group
-- (GET /users/{u}/activities, GET /groups/{g}/activities, GET /groups/{g}/feed).
CREATE TABLE IF NOT EXISTS activities_by_source (
  app_id      uuid,
  source_id   timeuuid,
  activity_id timeuuid,
  PRIMARY KEY ((app_id, source_id), activity_id)
) WITH CLUSTERING ORDER BY (activity_id DESC)
  AND compaction = { 'class': 'UnifiedCompactionStrategy' };

-- Materialized feed per owner user: own activities (written synchronously) plus activities of
-- followed users and joined groups (fanned out on write, eventually consistent).
CREATE TABLE IF NOT EXISTS feed_entries (
  app_id      uuid,
  owner_id    timeuuid,
  activity_id timeuuid,
  PRIMARY KEY ((app_id, owner_id), activity_id)
) WITH CLUSTERING ORDER BY (activity_id DESC)
  AND compaction = { 'class': 'UnifiedCompactionStrategy' };
