# Monitoring Losergrid: a tutorial

This tutorial shows how to watch a running Losergrid with three tools:

| Tool | Answers | URL |
|---|---|---|
| **Grafana** | "Is the system healthy right now? Since when is it not?" | http://localhost:3000 |
| **Prometheus** | "What exactly is the number?" Ad hoc metric queries. | http://localhost:9090 |
| **Jaeger** | "Why was *this* request slow or failing?" | http://localhost:16686 |

Grafana and Prometheus show **metrics**: counts and latencies summed over all requests. Jaeger
shows **traces**: one request, step by step. Begin with Grafana to find *when* and *what*, and then
go to Jaeger to find *why*.

## 1. Start the stack

The observability services are in a second compose file. Use it on top of the main one:

```sh
GRAFANA_ADMIN_PASSWORD=change-me \
  docker compose -f docker-compose.yml -f docker-compose.observability.yml up -d
```

This adds Prometheus, Grafana and Jaeger. It also changes the `api` service: OpenTelemetry tracing
goes on (sent to Jaeger on port 4317) and logs become JSON. If the main stack was already running,
the `api` container is recreated. Your data stays, but the API signs tokens with a temporary key,
so tokens from before the restart stop working.

Check that everything is up:

```sh
curl -s localhost:8080/q/health/ready                     # API: {"status":"UP",...}
curl -s localhost:9090/api/v1/targets \
  | jq -r '.data.activeTargets[] | "\(.scrapeUrl) \(.health)"'   # http://api:8080/q/metrics up
curl -s localhost:16686/api/services | jq -r '.data[]'    # losergrid-api, after the first request
```

To stop: `docker compose -f docker-compose.yml -f docker-compose.observability.yml down`. That keeps
the data. Add `-v` only to wipe all data, including Cassandra and the search index.

### Make some traffic

An idle system gives empty charts. This script creates an org and an app, writes 50 entities and
runs 30 queries. It uses the default superuser password from `docker-compose.yml`.

```sh
LG=http://localhost:8080; ORG=mon-$RANDOM; APP=eats
T=$(curl -s $LG/management/token -H 'content-type: application/json' \
  -d '{"grant_type":"password","username":"superuser","password":"superuser"}' | jq -r .access_token)
curl -s $LG/management/organizations -H "authorization: Bearer $T" -H 'content-type: application/json' \
  -d "{\"organization\":\"$ORG\",\"username\":\"admin-$ORG\",\"email\":\"admin@$ORG.example\",\"password\":\"password1\"}" >/dev/null
curl -s $LG/management/orgs/$ORG/apps -H "authorization: Bearer $T" -H 'content-type: application/json' \
  -d "{\"name\":\"$APP\"}" >/dev/null
for i in $(seq 1 50); do
  curl -s -o /dev/null $LG/$ORG/$APP/restaurants -H "authorization: Bearer $T" \
    -H 'content-type: application/json' -d "{\"name\":\"r$i\",\"stars\":$((i%5+1))}"
done
for i in $(seq 1 30); do
  curl -s -o /dev/null "$LG/$ORG/$APP/restaurants?ql=select%20*%20where%20stars%3E3" \
    -H "authorization: Bearer $T"
done
```

Prometheus collects metrics every 15 seconds, so wait about 30 seconds before you look.

## 2. Grafana: the overview dashboard

Open http://localhost:3000. You can view without logging in. To edit, log in as `admin` with
`GRAFANA_ADMIN_PASSWORD` (default `admin`).

Go to **Dashboards → Losergrid → Losergrid Overview**. The dashboard is loaded from
`observability/grafana/dashboards/losergrid-overview.json` and refreshes every 30 seconds. Set the
time range (top right) to **Last 15 minutes** while you test.

### The panels

The panels follow the path of a request: HTTP in, then Cassandra, NATS, the indexer and the search backend (OpenSearch by default, or Solr).

```
 client ──HTTP──▶ API ──CQL──▶ Cassandra               (source of truth)
                   │
                   └──publish──▶ NATS ──▶ indexer ──▶ OpenSearch / Solr (about 1 s behind)
                   ▲                                        │
                   └────────────── ql query ◀───────────────┘
```

| Panel | Query (simplified) | Healthy | Worry when |
|---|---|---|---|
| **HTTP request rate** | `sum(rate(http_server_requests_seconds_count))` | Follows your traffic | It drops to 0 under load: the API is down or clients cannot reach it |
| **HTTP latency p50 / p99** | `histogram_quantile` over `http_server_requests_seconds_bucket` | p50 a few ms, p99 tens of ms | p99 rises and p50 does not: a slow dependency or long-tail queries |
| **HTTP error rate (5xx share)** | 5xx count ÷ all requests | 0 | Above 0. 4xx are client errors and are not counted here. |
| **Indexer lag p50 / p99** | `losergrid_indexer_lag_ms` | Under about 1.5 s | Rising steadily: the indexer is falling behind and search results are stale |
| **Indexer throughput and failures** | `losergrid_indexer_documents_indexed_total`, `losergrid_indexer_failures_total` | Indexed rate follows the write rate; failures 0 | Any failures: batches are retried, then dead-lettered (see §5) |
| **CQL request latency p50 / p99** | `losergrid_session_cql_requests_seconds` | About 1–5 ms | Tens of ms or more: Cassandra is overloaded, compacting or short of heap |
| **Search query latency p50 / p99** (+ errors/s) | `losergrid_search_query_seconds` | Low tens of ms | Errors above 0, or latency growing with data size |
| **NATS publish latency p99 and failures** | `losergrid_nats_publish_seconds` | Under 5 ms, failures 0 | Failures: the write is already in Cassandra, but the API returns 500 and the entity is not indexed |

Two rules help you read the panels:

- **p50 vs p99.** p50 is the typical request; p99 is the slowest 1 %. If only p99 moves, a few
  requests are slow; look at traces. If p50 moves too, everything is slow; look at a resource.
- **Writes vs search.** Writes touch Cassandra and NATS. Search (`ql`) touches OpenSearch (or Solr). Reading an
  entity by UUID or name reads Cassandra only. A search backend problem breaks queries, not writes.

### A quick experiment

Run the write loop from §1 again, but with 500 entities. Watch:

1. **HTTP request rate** and **Indexer throughput** rise together.
2. **Indexer lag** stays near 1 s. OpenSearch (`refresh_interval`) and Solr (`autoSoftCommit`) make
   new documents visible once a second, so lag cannot go much below that.
3. Stop the loop. Throughput falls to 0 and lag has no new data. A gap in the lag line is normal
   when nothing is written.

## 3. Prometheus: ask your own questions

Open http://localhost:9090, or in Grafana use **Explore** with the **Prometheus** data source.
Grafana Explore has a better editor and charts; the Prometheus UI is useful to check targets
(**Status → Targets**).

### What is collected

The API publishes all metrics at http://localhost:8080/q/metrics. Look at the raw text:

```sh
curl -s localhost:8080/q/metrics | grep -o '^losergrid_[a-z_]*' | sort -u
```

| Metric | Type | Labels |
|---|---|---|
| `http_server_requests_seconds_*` | histogram | `method`, `uri` (route template, such as `/{org}/{app}/{collection}`), `status`, `outcome` |
| `losergrid_indexer_lag_ms_*` | histogram | none |
| `losergrid_indexer_documents_indexed_total` | counter | none |
| `losergrid_indexer_failures_total` | counter | none |
| `losergrid_session_cql_requests_seconds_*` | histogram | `session` |
| `losergrid_search_query_seconds_*` | histogram | `backend` (`opensearch`, `solr`), `outcome` = `success` / `error` |
| `losergrid_nats_publish_seconds_*` | histogram | `outcome` = `success` / `error` |

No metric has an org, app, collection or entity label. That keeps the number of time series small,
but it means metrics cannot tell you *which tenant* is slow. Use traces for that (§4).

### Useful queries

Request rate per route and status:

```promql
sum by (method, uri, status) (rate(http_server_requests_seconds_count[5m]))
```

The five slowest routes (p99):

```promql
topk(5, histogram_quantile(0.99,
  sum by (le, method, uri) (rate(http_server_requests_seconds_bucket[5m]))))
```

Client errors (4xx) by route, for example many 401s after a token key change:

```promql
sum by (uri, status) (rate(http_server_requests_seconds_count{status=~"4.."}[5m]))
```

Average indexer lag in seconds:

```promql
sum(rate(losergrid_indexer_lag_ms_sum[5m])) / sum(rate(losergrid_indexer_lag_ms_count[5m])) / 1000
```

Is indexing keeping up with writes? A value near 1 is good:

```promql
sum(rate(losergrid_indexer_documents_indexed_total[5m]))
  / sum(rate(http_server_requests_seconds_count{method=~"POST|PUT|DELETE", uri=~"/\\{org\\}/\\{app\\}/.*"}[5m]))
```

Search query error share:

```promql
sum(rate(losergrid_search_query_seconds_count{outcome="error"}[5m]))
  / sum(rate(losergrid_search_query_seconds_count[5m]))
```

Notes:

- `rate(...[5m])` needs at least two samples in the window. With a 15 s scrape interval, a window
  shorter than `[1m]` gives gaps. In Grafana use `[$__rate_interval]`.
- `NaN` from `histogram_quantile` means there were no requests in the window, not an error.
- Counters reset to 0 when the API restarts. `rate()` handles this; raw counter values do not.

## 4. Jaeger: follow one request

Open http://localhost:16686.

1. **Service:** `losergrid-api`.
2. **Operation:** a route such as `POST /{org}/{app}/{collection}`, or *all*.
3. Optional **Tags** filter, for example `http.response.status_code=500`.
4. Optional **Min Duration**, for example `100ms`, to find only slow requests.
5. Click **Find Traces**. The scatter chart at the top shows duration over time; outliers are easy
   to see.

`/q/metrics` and `/q/health/*` are not traced, so Prometheus scrapes do not fill Jaeger.

### Reading a trace

Open a `POST /{org}/{app}/{collection}` trace. You see a waterfall like this:

```
POST /{org}/{app}/{collection}          15 ms
├─ cassandra.execute                     2 ms
├─ cassandra.execute                     1 ms
├─ …                                            (one span per CQL statement)
└─ nats.publish                          1 ms   (the entity.upserted event)
```

| Span | Meaning |
|---|---|
| `GET` / `POST` / `PUT` / `DELETE <route>` | The HTTP request. Tags: `http.route`, `http.response.status_code`, `url.path`, `client.address`. |
| `cassandra.execute`, `cassandra.prepare` | One CQL statement. Many short ones are normal: one write touches several tables. |
| `search.query` | The search backend part of a `ql` query or a connection list (`db.system` names the backend). |
| `nats.publish` | The event that the indexer and activity fan-out consume. |
| `indexer.index_batch` | One indexer batch (up to 100 events). **A separate trace.** |

What to look for:

- **One long child span** is the slow dependency. Compare it with the matching latency panel in
  Grafana.
- **Many child spans in a row**, such as dozens of `cassandra.execute`, means too much work per
  request: a large batch, deep paging or many connections.
- **A long gap with no child span** is time spent in the API itself: JSON, password hashing
  (Argon2id at login is slow by design), or waiting for a thread.

### From a write to the index

The indexer runs out of band, so its work is a separate trace. Find it with operation
`indexer.index_batch`. The tag `messaging.batch.message_count` gives the batch size. Its
**References** list has a `FOLLOWS_FROM` link for each request that produced an event in the
batch. Click one to jump to that request's trace. This is the best way to answer "I wrote it, why
can't I find it?":

1. Find the write's trace (operation `POST /{org}/{app}/{collection}`, tag
   `url.path=/<org>/<app>/<collection>`).
2. Check it has a `nats.publish` span. If it has none, the event was never sent.
3. Find the `indexer.index_batch` trace a moment later that links back to it. If there is none,
   the indexer has not processed it (see §5).

### From logs to traces

With JSON logs on, every log line written during a request has the trace ID in `mdc.traceId`:

```sh
docker compose logs api --no-log-prefix | jq -rc 'select(.level=="ERROR" or .level=="WARN")
  | [.timestamp, .level, .mdc.traceId, .message] | @tsv'
```

Paste the trace ID into Jaeger's search box (top left) to open that request.

## 5. Common problems

| Symptom in Grafana | Check | Likely cause and fix |
|---|---|---|
| All panels empty | Prometheus **Status → Targets** | Target `down`: the API is not running or not reachable as `api:8080`. For the API in Maven dev mode, change the target in `observability/prometheus.yml` to `host.docker.internal:8080` and restart Prometheus. |
| HTTP 5xx above 0 | Jaeger, tag `http.response.status_code=500` | The failing span shows the cause. Common: Cassandra timeout or NATS publish failure. Then check `docker compose logs api`. |
| Many 401s after a restart | 4xx query in §3 | Without `LOSERGRID_JWT_PRIVATE_KEY`/`PUBLIC_KEY`, each API start uses a new signing key. Log in again, or set the keys. |
| Indexer lag growing | Indexer throughput; NATS consumer state (below) | The indexer cannot keep up, or the search backend is slow. Check the search latency panel and `docker compose logs opensearch` (or `solr`). |
| Indexer failures above 0 | NATS DLQ count (below) | A batch failed 3 times and went to `LOSERGRID_DLQ`. The API log has the search backend error. Usually a mapping problem in one document. |
| Search misses new entities, no failures | Lag panel; Jaeger link check in §4 | Under about 1 s this is normal: search is eventually consistent. Use `?sync=true` on writes when a test must read its own write. |
| CQL p99 high | `docker compose logs cassandra`; `docker stats` | Cassandra is short of heap (`MAX_HEAP_SIZE` is 1 GB in compose) or compacting. |

### NATS: the work queue

NATS is not in Prometheus, but its monitoring port shows how much work is waiting:

```sh
curl -s 'localhost:8222/jsz?streams=true&consumers=true&config=true' | jq -c '
  .account_details[].stream_detail[] | {stream: .config.name, messages: .state.messages,
    consumers: [.consumer_detail[]? | {name, pending: .num_pending,
      ack_pending: .num_ack_pending, redelivered: .num_redelivered}]}'
```

| Stream / consumer | Healthy |
|---|---|
| `LOSERGRID_EVENTS` / `losergrid-solr-indexer` | `pending` and `ack_pending` near 0. A growing `pending` means indexer lag. |
| `LOSERGRID_ACTIVITIES` / `losergrid-activity-fanout` | `pending` near 0 |
| `LOSERGRID_DLQ` | `messages` = 0. Any message here is an event that was never indexed. |

`messages` on `LOSERGRID_EVENTS` is the retained history, not a backlog. Only `pending` is a backlog.

## 6. Change the dashboard

The dashboard is provisioned from a file and Grafana does not save UI changes to it. To change it:

1. In Grafana, edit the panel, then **Save dashboard → Save JSON to file** (or **Export → Export as
   JSON**).
2. Replace `observability/grafana/dashboards/losergrid-overview.json` with the file. Keep
   `"uid": "losergrid-overview"`.
3. Restart Grafana: `docker compose -f docker-compose.yml -f docker-compose.observability.yml restart grafana`.

For a scratch dashboard, use **Dashboards → New** instead. It is stored in the `grafana-data`
volume and is lost with `down -v`.

## 7. Beyond local development

This stack is for a laptop: anonymous Grafana access, no alerting, 7 days of metric retention and
in-memory Jaeger storage (traces are lost when Jaeger restarts). For a shared environment:

- Keep `/q/metrics` off the public network. It needs no authentication.
- Add Prometheus alert rules. Good first alerts: 5xx share above 1 % for 5 minutes, indexer p99 lag
  above 10 s, any increase in `losergrid_indexer_failures_total`, and the target being down.
- Send traces to a collector with persistent storage and set a sampling rate; tracing every request
  is fine locally but expensive under load.
- Collect the JSON logs into a log store. The `mdc.traceId` field links each log line to its trace.

See also: the **Observability** section of the [README](../README.md) and the
[architecture and internals guide](https://losergrid.org/docs/internals/).
