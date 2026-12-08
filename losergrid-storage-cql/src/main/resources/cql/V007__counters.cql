-- Phase 6: application counters, Usergrid-style.

-- One Cassandra counter row per (app, counter name, resolution, time bucket).
-- resolution is one of all, minute, hour, day, month. bucket is the bucket start in epoch
-- millis (UTC), or 0 for resolution 'all'. Counter tables hold only the primary key plus
-- counter columns, so the value is the only non-key column.
CREATE TABLE IF NOT EXISTS app_counters (
  app_id     uuid,
  name       text,
  resolution text,
  bucket     bigint,
  value      counter,
  PRIMARY KEY ((app_id, name, resolution), bucket)
) WITH CLUSTERING ORDER BY (bucket ASC);

-- Counter names per application, so they can be listed. Written with a regular upsert.
CREATE TABLE IF NOT EXISTS app_counter_names (
  app_id uuid,
  name   text,
  PRIMARY KEY ((app_id), name)
);
