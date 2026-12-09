# Losergrid

A clean-room, modern successor to [Apache Usergrid](https://usergrid.apache.org/)'s Backend-as-a-Service REST API:
schemaless JSON collections, directed entity graphs, path-based RBAC and SQL-like `ql` queries over every field.
It's built on Apache Cassandra 5 (CQL) and Apache Solr 9.

- **GitHub:** [github.com/losergrid](https://github.com/losergrid)
- **Design:** [docs/LoserGrid-Architecture-and-Plan.html](docs/LoserGrid-Architecture-and-Plan.html)
- **Internals:** [docs/losergrid-internals.html](docs/losergrid-internals.html), how it works today: data model, storage, request flows, auth, RBAC, portal and patterns

> **Core rule:** Cassandra is the only source of truth. Solr is a derived index that can always be rebuilt from Cassandra.

## Stack

| Layer | Choice |
|---|---|
| Runtime | Java 25 (virtual threads) |
| REST | Quarkus 3 |
| Database | Apache Cassandra 5.0 with the Apache Cassandra Java Driver 4.x |
| Search | Apache Solr 9 (SolrCloud) with SolrJ |
| Events | NATS JetStream |
| Query grammar | ANTLR 4 |
| Assets | S3 API (RustFS locally) |
| Build | Maven (wrapper included) |

## Repository layout

```
losergrid/
├── docker-compose.yml        # Cassandra 5 + SolrCloud 9 + NATS JetStream + RustFS
├── solr/                     # configset (dynamic-field schema) and collection init script
├── losergrid-core/           # Domain models, JSON flattener, RBAC matcher, events
├── losergrid-ql/             # ANTLR 4 grammar (UsergridQL.g4) and ql → SolrJ compiler
├── losergrid-storage-cql/    # CQL schema migrations, Entity/Graph/Tenant DAOs
├── losergrid-indexer/        # NATS consumer, batching Solr upserter, full re-indexer
├── losergrid-api/            # Quarkus REST API, OAuth2/JWT, OpenAPI, asset streaming
├── losergrid-tck/            # Usergrid REST compatibility suite (Testcontainers)
├── losergrid-ui/             # Admin Portal (Phase 6)
├── sdk-check/                # Apache Usergrid Node.js SDK run against Losergrid
└── docs/                     # Tutorial, internals guide, architecture and plan
```

## Quickstart

Prerequisite: Docker. Nothing else (the image build brings its own JDK 25 and Node 24).

```sh
docker compose up --build        # Cassandra, SolrCloud, NATS, RustFS and the API (first build takes a few minutes)
```

When the `api` container is healthy, open <http://localhost:8080/portal> and log in as
`superuser` with password `superuser`, then create an organization and an app and run `ql`
queries in the Data view. The same from the command line:

```sh
TOKEN=$(curl -s localhost:8080/management/token -H 'Content-Type: application/json' \
  -d '{"grant_type":"password","username":"superuser","password":"superuser"}' | jq -r .access_token)
curl -s localhost:8080/management/organizations -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"organization":"acme","username":"ada","password":"ada-pw"}'
curl -s localhost:8080/management/organizations/acme/apps -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"name":"eats"}'
curl -s -X POST 'localhost:8080/acme/eats/dishes?sync=true' -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"name":"pizza","price":12}'
curl -s -G localhost:8080/acme/eats/dishes -H "Authorization: Bearer $TOKEN" \
  --data-urlencode 'ql=select * where price > 10'
```

Configuration (environment variables read by `docker-compose.yml`):

| Variable | Default | Purpose |
|---|---|---|
| `LOSERGRID_SUPERUSER_PASSWORD` | `superuser` | Password of the `superuser` system administrator. Change it for anything but a local trial |
| `LOSERGRID_AUTH_SUPERUSER_PASSWORD`, `LOSERGRID_AUTH_SUPERUSER_PASSWORD_RESET` | unset, `false` | Bootstrap password of the system administrator, and the reset switch described above. `docker-compose.yml` passes only `LOSERGRID_SUPERUSER_PASSWORD` to the `api` container, so add the reset variable there to use it with compose |
| `LOSERGRID_JWT_PRIVATE_KEY`, `LOSERGRID_JWT_PUBLIC_KEY` | unset | PEM keys (Ed25519 or RSA). Without them the API signs tokens with a temporary key, so tokens expire on every restart |

**Next: [the tutorial](docs/tutorial.md)** builds a small app step by step: users and login,
entities, `ql`, connections, roles, assets, activities, counters and the Usergrid Node.js SDK.

`docker compose down` stops the stack and keeps the data; `docker compose down -v` wipes it.
The compose file uses fixed development credentials for RustFS: do not expose it as is.

## Developer flow

Prerequisites: JDK 25, Docker, and Node 24 (the Maven build also builds the Admin Portal).

```sh
./mvnw verify                              # build all modules and run unit tests
docker compose up -d cassandra solr solr-init nats rustfs rustfs-init   # backing services only, no api container
./mvnw -pl losergrid-api -am quarkus:dev   # run the API in dev mode on :8080
curl localhost:8080/status
```

Do not start the `api` container and `quarkus:dev` together: both use port 8080. Rebuild the
container after code changes with `docker compose up -d --build api`.

`./mvnw verify` also runs the Testcontainers integration tests and the TCK, so it needs Docker.

## Authentication and RBAC

Auth is on by default (`losergrid.auth.enabled=true`). Dev mode creates a system administrator
`superuser` / `superuser`; in other environments set `losergrid.auth.superuser.password`.

The configured superuser password is a bootstrap value. The system administrator is created with
it only when it does not exist yet. After that, a restart keeps the stored password, including one
changed with `PUT /management/users/{username}/password`, even if the configured value is still
the old one. To overwrite the stored password on purpose, set
`losergrid.auth.superuser.password-reset=true` (env `LOSERGRID_AUTH_SUPERUSER_PASSWORD_RESET=true`).
It is off by default and logs a WARN at each overwrite; set it back to `false` afterwards. With no
password configured, no system administrator is created.

```sh
# Admin token, then an org with its first admin, then an app
TOKEN=$(curl -s localhost:8080/management/token -H 'Content-Type: application/json' \
  -d '{"grant_type":"password","username":"superuser","password":"superuser"}' | jq -r .access_token)
curl -s localhost:8080/management/organizations -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"organization":"acme","username":"ada","password":"ada-pw"}'

# App user signup (allowed for guests) and login
curl -s localhost:8080/acme/eats/users -H 'Content-Type: application/json' \
  -d '{"username":"dave","password":"dave-pw"}'
curl -s localhost:8080/acme/eats/token -H 'Content-Type: application/json' \
  -d '{"grant_type":"password","username":"dave","password":"dave-pw"}'
```

| Endpoint | Grants |
|---|---|
| `POST /management/token` | `password` (admin users), `client_credentials` (org credentials), `refresh_token` |
| `POST /{org}/{app}/token` | `password` (app `/users`), `client_credentials` (app or org credentials), `refresh_token` |
| `POST …/token/revoke` | Revokes an access or refresh token |
| `PUT /{org}/{app}/users/{user}/revoketoken?token=` | Revokes one of the user's tokens (SDK `logout`) |
| `PUT /{org}/{app}/users/{user}/revoketokens` | Revokes every access and refresh token of the user (SDK `logoutAllSessions`). Allowed for the user themself and for app and org administrators |

**Session invalidation.** Each admin user and each app user has a session version in the
`session_versions` table (`admin:<username>`, `user:<appId>:<userId>`; epoch milliseconds of the
last bump, 0 if none). Admin and user access tokens carry it in the `sv` claim, and refresh tokens
store it. Every authenticated request and every `refresh_token` grant reads the current version
(one partition read) and refuses a token whose version is older: access tokens get `401
invalid_token`, refresh grants get `400 invalid_grant`. The version is bumped by an admin password
change or reset, an app-user password change (`PUT /users/{user}/password` or a `password` field on
an entity update), deleting a user, `revoketokens`, and a bootstrap reset of the superuser password.
A fresh login after the bump gets a token with the new version. Client-credential tokens are not
versioned. There is no cache: a bump is effective on every node as soon as the write is visible at
the driver's consistency level, so the staleness bound is Cassandra replication, not a TTL.
Tokens issued before this feature carry no `sv` (read as 0) and stay valid until their first bump.

Tokens are EdDSA-signed JWTs with `sub`, `type` (`admin`, `user` or `client`), `org`, `app` and
`username`. Set `losergrid.auth.jwt.private-key` and `public-key` (PEM, Ed25519 or RSA) in
production; without them each node signs with a temporary key. Passwords are hashed with Argon2id
and stored outside the entity payload. Client credentials come from
`POST /management/orgs/{org}/credentials` and `POST /management/orgs/{org}/apps/{app}/credentials`.

### Rate limits on token endpoints

Argon2id is deliberately expensive, so the public token endpoints (`/management/token` and
`/{org}/{app}/token`, all grants) are throttled. Each request is checked against two keys:

- the **client IP**, so one address cannot spray many accounts;
- the **identity**: username or `client_id`, per org/app (`/management/token` has its own
  scope), compared case-insensitively, so many addresses cannot hammer one account.
  `refresh_token` requests have no account name and are limited by IP only.

Each key has two token buckets: **attempts** (every request) and **failures** (rejected
credentials only; 401 or `invalid_grant`). A bucket allows a burst of N and refills N per
`window`. A request is refused when any of its buckets is empty; refused requests never reach
password hashing. A successful login does not refund tokens or reset anything. The response is
`429` with a `Retry-After` header (whole seconds) and the usual error body:

```json
{"error":"too_many_requests","error_description":"Too many authentication attempts; retry later"}
```

| Property (`losergrid.auth.rate-limit.`) | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Turns the limiter off when false |
| `window` | `PT1M` | Time to refill a drained bucket completely |
| `ip.max-attempts` / `ip.max-failures` | `120` / `20` | Per client IP, per window |
| `identity.max-attempts` / `identity.max-failures` | `30` / `5` | Per username or client id, per window |
| `trust-forwarded-for` | `false` | Take the client IP from `X-Forwarded-For` |
| `max-keys` | `100000` | Bound on tracked keys per bucket set |

**Client IP.** By default it is the socket peer address. Set `trust-forwarded-for=true` only when a
trusted reverse proxy is the sole way to reach the API; the limiter then uses the *last*
`X-Forwarded-For` entry, the one your proxy appended (earlier entries are client-controlled). Behind
a proxy without this flag every user shares the proxy's IP.

**Cluster behavior.** The limiter is per node and in memory. It needs no extra infrastructure and
adds no Cassandra load to the login path, but the effective limit is N per node: with a load
balancer spreading requests over K nodes an attacker gets up to K times the configured limits, and
counters reset on restart. A shared Cassandra counter would make the limit exact, at the price of
a write per login and a new failure mode when Cassandra is slow; for brute-force protection, a
K-fold budget is acceptable, so size the limits with the node count in mind (or use sticky routing
by client IP). If the key map is full of active keys (`max-keys`), keys not yet tracked are not
limited; the IP keys still apply.

**Trade-off.** Per-identity limits let an attacker lock a known username out for a while by failing
logins on purpose. The lock-out is temporary (it lasts until the failure bucket refills) and
refresh tokens, already issued access tokens and other accounts are unaffected. Limits on
expensive writes are not implemented yet.

Every app gets three roles. Permissions use Usergrid's grammar, `operations:path`, with Ant-style
paths (`*` is one segment, `**` is any depth) and the `${user}` variable.

| Role | Applies to | Initial permissions |
|---|---|---|
| `guest` | Every request | `post:/users` |
| `default` | Every app user | `get:/**`, `get,post,put,delete:/users/${user}/**` |
| `admin` | Users given the role | `get,post,put,delete:/**` |

Manage them with `POST/DELETE /{org}/{app}/roles/{role}/permissions`,
`/users/{user}/roles/{role}`, `/groups/{group}/roles/{role}`, `/groups/{group}/users/{user}` and
per-user grants at `/users/{user}/permissions`. Only org admins, clients and app users with the
`admin` role can change roles, permissions or group membership.

## Binary assets

`PUT /{org}/{app}/{collection}/{id}` with a non-JSON `Content-Type` stores the body in S3
(RustFS locally) under `{appId}/{entityId}` and records `file-metadata` (`content-type`,
`content-length`, `checksum` (MD5), `etag`) on the entity. `GET` with a matching `Accept` header,
or `?download=true`, streams it back.

Useful local URLs:

- Admin Portal: http://localhost:8080/portal
- API status: http://localhost:8080/status
- Health: http://localhost:8080/q/health
- Swagger UI (dev mode): http://localhost:8080/q/swagger-ui
- Solr admin: http://localhost:8983/solr
- NATS monitoring: http://localhost:8222
- RustFS console: http://localhost:9001 (`losergrid` / `losergrid-dev-secret`)

## Activities and feeds

Usergrid-compatible activity streams for users and groups.

| Endpoint | What it does |
|---|---|
| `POST /{org}/{app}/users/{user}/activities` | Post an activity. Body: Usergrid shape (`verb` is required; `content`, `title`, `object`, `actor`, `published`, ... are kept as sent). `actor` defaults to the user (`displayName`, `username`, `uuid`, `email`, `image`), `published` to now (epoch ms). Returns the Usergrid envelope with the new `activity` entity |
| `GET /{org}/{app}/users/{user}/activities` | The user's own activities, newest first. Cursor paged. Also accepts `ql` (needs Solr), for example `?ql=select * where verb='like'` |
| `GET /{org}/{app}/users/{user}/feed` | The user's own activities plus those of users they follow (`user -following-> other`) and of groups they belong to, newest first. Cursor paged |
| `POST /{org}/{app}/groups/{group}/activities`, `GET .../activities` | Post to, and list, a group's activities |
| `GET /{org}/{app}/groups/{group}/feed` | A group's feed: the activities posted to the group |
| `GET /{org}/{app}/activities?ql=order by created desc` | The app-wide stream. An activity is an ordinary entity of type `activity` in the `activities` collection, so it is indexed in Solr and works with every entity endpoint and `ql` |

How it works:

- Posting writes the `activity` entity, a `user/group -activities-> activity` edge, a row in `activities_by_source` and, for a user, the author's own `feed_entries` row, then returns. Those are visible at once (read your own writes).
- It then publishes an `ActivityEvent` on its own JetStream stream (`LOSERGRID_ACTIVITIES`, subject `activities.fanout`, durable `losergrid-activity-fanout`), separate from the Solr indexing events. `ActivityFanoutWorker` (`losergrid-indexer`, started with the Solr worker when `losergrid.nats.indexer-enabled=true`) reads the followers of the author (users with a `following` edge) or the members of the group, and writes one `feed_entries` row each, in chunks of 200 with concurrent async writes. Messages that fail five deliveries go to the DLQ stream (`dlq.losergrid.activities.fanout`). A message is terminated only after the DLQ publish is acknowledged; if the DLQ publish fails (three quick tries), the worker naks it with a 5 s delay so JetStream redelivers it, and counts and logs the failure. JetStream stops redelivering at the delivery limit, so if the DLQ stays down that long the event remains in `LOSERGRID_ACTIVITIES` (the error log names its stream sequence) for manual replay.
- Both tables are keyed `((app_id, owner_id), activity_id DESC)`, where `activity_id` is the activity's timeuuid, so reads are newest first and a row written twice is the same row. A redelivered or retried fan-out is therefore safe.
- If NATS is off, the API fans out inline. If the publish fails, the API retries it (3 tries), then fans out inline (3 tries; the fan-out is idempotent). If every attempt fails, the post returns `503 activity_fanout_unavailable` instead of success, and `losergrid_activity_fanout_inline_total{outcome="error"}` counts it. The activity and the author's feed row are already stored, so the client should not repost it. There is no durable pending-fan-out record: a crash between the Cassandra writes and the publish still loses the fan-out (follow-up).

Consistency: **followers and group members see a new activity eventually**, normally within milliseconds to a second, but with no upper bound if the consumer is down (the stream keeps the event until it runs). The audience is read when the consumer handles the event, so someone who follows afterwards does not get older activities, and an unfollow does not remove entries already written. The author's own feed and activity list are immediately consistent.

Deletes: deleting a user or group removes its own `activities_by_source` and `feed_entries` partitions. The activities stay in the `activities` collection, and rows in other users' feeds are not hunted down; reads skip an activity that no longer exists, so a deleted activity just disappears from feeds (a page can be shorter than `limit` while it still has a cursor). A feed partition holds one row per activity and is not bucketed, so a very active user's feed is a wide partition.

Access: these are ordinary app-data paths. The built-in `default` role (`get,post,put,delete:/users/${user}/**`) lets a user post to their own `/users/${user}/activities` and read their own `/users/${user}/feed`; posting to a group needs a permission such as `post:/groups/{group}/**`.


## Observability

**Metrics.** The API exposes Prometheus metrics at `/q/metrics` (unauthenticated, like `/q/health`; keep it off the public network). Names are stable and low-cardinality: no org, app, collection or entity ids appear in tags.

| Metric (Prometheus name) | Type | Meaning |
|---|---|---|
| `http_server_requests_seconds_*` | histogram | HTTP request rate, latency and status (Quarkus default, with buckets) |
| `losergrid_indexer_lag_ms_*` | histogram | Milliseconds from entity write (NATS publish) to Solr indexing |
| `losergrid_indexer_documents_indexed_total` | counter | Entities written to or removed from Solr by the indexer |
| `losergrid_indexer_failures_total` | counter | Failed index batches and dead-lettered messages |
| `losergrid_session_cql_requests_seconds_*` | histogram | Cassandra driver `cql-requests` (includes retries); tag `session` |
| `losergrid_solr_query_seconds_*` | histogram | Solr queries in the `ql` path; tag `outcome` = `success`/`error` |
| `losergrid_nats_publish_seconds_*` | histogram | NATS JetStream publishes; tag `outcome` = `success`/`error` |
| `losergrid_activity_fanout_delivered_total` | counter | Activity fan-out events written to feeds and acked |
| `losergrid_activity_fanout_failed_total` | counter | Fan-out attempts that failed (each retry counts) or unreadable events |
| `losergrid_activity_fanout_dead_lettered_total` | counter | Fan-out events moved to the DLQ stream and terminated |
| `losergrid_activity_fanout_dlq_publish_failures_total` | counter | Failed DLQ publishes; the event is nak'ed and redelivered, not lost. Alert on any increase |
| `losergrid_activity_fanout_pending` | gauge | Fan-out events not yet acked (pending plus in flight), refreshed every 5 s; a steadily rising value means a stuck or slow consumer |
| `losergrid_activity_fanout_inline_total` | counter | API-side inline fan-out after a failed publish; tag `outcome` = `success`/`error` (`error` means the post got a 503) |

**Tracing.** OpenTelemetry is off by default (`quarkus.otel.sdk.disabled=true`). Turn it on with `QUARKUS_OTEL_SDK_DISABLED=false` and `QUARKUS_OTEL_EXPORTER_OTLP_ENDPOINT=http://<collector>:4317`. A request trace holds the HTTP span, `cassandra.execute`/`cassandra.prepare`, `solr.query` and `nats.publish`. The trace context travels in NATS message headers; the indexer's `indexer.index_batch` span is a separate trace with a link to each producing request.

**Logs.** Set `LOSERGRID_LOG_JSON=true` for one JSON object per log line (off by default).

**Local stack.** `docker-compose.observability.yml` adds Prometheus, Grafana and Jaeger on top of the main file, and turns tracing and JSON logs on for the `api` service:

```sh
GRAFANA_ADMIN_PASSWORD=change-me docker compose -f docker-compose.yml -f docker-compose.observability.yml up
```

- Grafana: http://localhost:3000 (anonymous viewer; the "Losergrid Overview" dashboard is in the Losergrid folder; admin password from `GRAFANA_ADMIN_PASSWORD`, default `admin`)
- Prometheus: http://localhost:9090
- Jaeger: http://localhost:16686

Prometheus scrapes `api:8080`. For the API in Maven dev mode on the host, edit the target in `observability/prometheus.yml` to `host.docker.internal:8080`.

## Counters

Application counters follow Usergrid's `events` and `counters` endpoints. Each increment updates
every resolution (`all`, `minute`, `hour`, `day`, `month`, bucketed in UTC) in one Cassandra counter
batch. `POST /{org}/{app}/events` takes an optional `timestamp` (epoch millis, default now) and
integer deltas. It does not store an event entity, as Usergrid does. Names are letters, digits,
`_` and `-`, joined by `.`, up to 128 characters.

```sh
# Increment two counters at a point in time
curl -s localhost:8080/acme/eats/events -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"timestamp": 1767225600000, "counters": {"orders": 1, "api.calls": 3}}'

# List counter names
curl -s localhost:8080/acme/eats/counters -H "Authorization: Bearer $TOKEN"

# Daily values over a time range (resolution defaults to all; at most 1000 buckets per counter)
curl -s "localhost:8080/acme/eats/counters?counter=orders&resolution=day&start_time=1767225600000&end_time=1767312000000" \
  -H "Authorization: Bearer $TOKEN"
# {"action":"get","counters":[{"name":"orders","values":[{"timestamp":1767225600000,"value":1}]}], ...}
```

Buckets with no increments are omitted. Writes need the app `admin` role (or an org admin or client);
reads use the usual `get:/**` permission.

## Usergrid client compatibility

The Apache Usergrid Node.js SDK (npm `usergrid` 2.0.0-rc.2) runs against Losergrid unchanged: app user
signup and login, client credentials, entity CRUD by uuid and name, `ql` queries with cursor paging,
connections in both directions, binary assets (multipart upload and download), `/users/me` and logout.
Point it at `baseUrl: 'http://localhost:8080'` with your org and app:

```sh
cd sdk-check && npm ci --ignore-scripts
eval "$(./setup.sh)"      # creates org "sdkcheck" and app "sdkapp" through the REST API
npm run check             # 25 steps through the SDK's public API, exit code 1 on failure
./run-sdk-tests.sh        # the SDK's own live-server mocha suite: 188 of 196 pass
```

Differences from Usergrid that the SDK suite still shows, all intentional or not yet built: OAuth error
codes (`invalid_client`, `invalid_token`) and `409 entity_unique_property_exists` instead of Usergrid's
`invalid_grant`, `auth_bad_access_token` and `400 duplicate_unique_property_exists`; a token `ttl` is in
milliseconds as in Usergrid but is capped at the server's `access-token-ttl`; `ql` results lag writes by
about a second. Details are in [sdk-check/README.md](sdk-check/README.md).

## Roadmap

| Phase | Scope | Status |
|---|---|---|
| 0 | Scaffolding: modules, dev stack, schema, `/status` | ✅ Done |
| 1 | Management API, tenants, core CQL entity CRUD, unique keys | ✅ Done |
| 2 | Graph connections and `/connecting` | ✅ Done |
| 3 | Async indexing pipeline and Solr dynamic schema | ✅ Done |
| 4 | ANTLR 4 `ql` compiler and cursors | ✅ Done |
| 5 | OAuth 2.0, path-based RBAC, assets and TCK | ✅ Done |
| 6 | Activity feeds, counters, observability, Admin UI | ✅ Done |

### Phase 6 — BaaS extras, observability and Admin UI

| Item | Scope | Status |
|---|---|---|
| Docker image | One image for the API and the Admin Portal; `api` service in `docker-compose.yml` | ✅ Done |
| Observability | Prometheus metrics (`losergrid_indexer_lag_ms`, CQL and Solr latency, NATS publish), OpenTelemetry traces through NATS, Grafana dashboard and Jaeger in `docker-compose.observability.yml`, optional JSON logs | ✅ Done |
| Activity feeds | User and group activities, feeds copied to followers and group members through NATS | ✅ Done |
| Counters | Cassandra counter tables, `POST /events`, `GET /counters` | ✅ Done |
| Admin Portal (`losergrid-ui`) | React SPA modeled on the Usergrid portal, served at `/portal`; Playwright end-to-end tests. See [losergrid-ui/README.md](losergrid-ui/README.md) | ✅ Done |
| Usergrid client check | Apache Usergrid Node.js SDK: 25/25 checks and 188/196 of its own tests pass. See [sdk-check/README.md](sdk-check/README.md) | ✅ Done |

Exit criteria (met): someone runs `docker compose up`, opens the Admin UI, creates an app, runs `ql`
queries, and points an existing Usergrid client at Losergrid.

### Backlog

From the design but not yet scheduled:

- API rate limiting
- Presigned-URL redirects for asset downloads
- A dedicated Solr collection for very large tenants
- Kafka as an alternative to NATS JetStream

Follow-ups from Phase 5:

- `/management/jwks` endpoint for the token public key
- Organization and application deletion
- `HEAD`, range requests and `Content-Length` on asset downloads
- Use fully qualified CQL table names (Cassandra 5 warns about per-statement keyspaces)
- Cache the per-request token revocation check

Follow-ups from Phase 6:

- `ql` prefix search with a hyphen in the term (`path contains 'grp-x*'`) finds nothing
- Store an `event` entity for `POST /events`, as Usergrid does; write a multi-counter event in one batch
- `/events` and `/counters` shadow collections with those names
- Feeds are one partition per user (wide for very active users); follows do not backfill older activities
- Usergrid error codes the SDK expects (`invalid_grant`, `auth_bad_access_token`, `duplicate_unique_property_exists`) are kept as the OAuth/Losergrid codes on purpose
- Portal: the group picker only refreshes when the filter changes; one unexplained flake where a new role did not appear in the list
