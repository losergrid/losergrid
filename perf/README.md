# Losergrid performance harness

Load tests for the Losergrid API, a raw Cassandra baseline, and an HTML report with charts and
tables. It runs against the local Docker Compose stack (to try it) or a throwaway cluster on
DigitalOcean (for numbers worth publishing).

| Piece | What it is |
|---|---|
| `run.sh` | Entry point: `seed`, `run`, `sweep`, `opcost`, `baseline`, `cassandra-stats`, `report` |
| `k6/seed.js` | Creates an org and app and loads users, restaurants and follow edges |
| `k6/workload.js` | One mix at a fixed arrival rate, with a warm-up phase |
| `k6/lib.js` | The operations, the mixes, tokens and the key distribution |
| `report/report.mjs` | Builds `report.html` from k6 summaries, Prometheus and `nodetool` output (Node 18+, no dependencies) |
| `terraform/` | The DigitalOcean test cluster |

k6 runs from the `grafana/k6` Docker image, so only Docker is needed on the load generator.
Results go to `perf/results/` (ignored by git).

## How it measures

- **Open model, no coordinated omission.** k6 starts requests at the target rate whatever the
  server does. A slow server shows up as higher latency and *dropped* requests, not as a lower
  request rate with good-looking latency.
- **Warm-up, then measure.** Each run starts with a warm-up at the same rate; only the measure
  phase is reported.
- **Per-operation numbers.** Every request is tagged with its operation (`get`, `query`,
  `create`, …), so the report has p50/p90/p99/p99.9/max per operation.
- **Server side from Prometheus.** For each run's measure window the report asks Prometheus for
  CQL, search and NATS calls per API request, their p99 latencies, indexer lag and failures, and
  draws time series of request rate, HTTP p99, CQL p99 and indexer lag.
- **Skewed keys.** Reads and updates pick entities with a power-law skew (`SKEW`, default 3:
  low-numbered entities are hot), like real traffic. `SKEW=1` is uniform.

### Operations and mixes

| Operation | Request | Backend work |
|---|---|---|
| `get` | `GET /restaurants/{name}` | unique-key lookup + entity read |
| `query` | `GET /restaurants?ql=select * where cuisine = … and stars >= … order by created desc` | Search query + entity reads |
| `create` | `POST /restaurants` (about 300-byte document, unique name) | LWT unique claim, entity row, membership, NATS event, indexing |
| `update` | `PUT /restaurants/{name}` | read, merge, write, NATS event, indexing |
| `connect` | `POST /users/{u}/likes/restaurants/{r}` | 4-row edge write |
| `connections` | `GET /users/{u}/likes` | edge range read + entity reads |
| `activity` | `POST /users/{u}/activities` | activity write + fan-out to followers' feeds |
| `feed` | `GET /users/{u}/feed` | feed partition read |

| Mix | Get | Query | Connections | Feed | Create | Update | Connect | Activity |
|---|---|---|---|---|---|---|---|---|
| `read-heavy` | 40 | 15 | 10 | 20 | 5 | 5 | 3 | 2 |
| `balanced` | 25 | 10 | 5 | 10 | 20 | 15 | 10 | 5 |
| `write-heavy` | 5 | | | | 70 | 15 | 5 | 5 |

`MIX=only:<operation>` runs one operation alone (`opcost` does this for each).

## Try it locally

With the stack and the observability services running
(`docker compose -f docker-compose.yml -f docker-compose.observability.yml up -d`):

```sh
RESTAURANTS=2000 USERS=200 FOLLOWS=5 perf/run.sh seed
export SESSION=local
MIX=balanced RATE=50 DURATION=1m WARMUP=20s perf/run.sh run
MIX=read-heavy RATES="25 50 100 200" DURATION=40s WARMUP=10s perf/run.sh sweep
OPCOST_DURATION=30s perf/run.sh opcost
BASELINE_OPS=50000 perf/run.sh baseline
perf/run.sh cassandra-stats
perf/run.sh report            # perf/results/local/report.html
```

After `seed`, let the indexer catch up before measuring: watch "Indexer lag" in Grafana fall back
to about a second (with a large data set this takes a while). Otherwise the first run's indexer lag
shows the seed backlog, not the workload.

Laptop numbers only show that the harness works: everything shares one machine.

## Run it on DigitalOcean

The cluster: 3 Cassandra nodes (replication factor 3), 1 node for OpenSearch, NATS and RustFS,
2 API nodes and a load generator, in a private VPC. Only SSH is open, and only from your
address. With the default sizes it costs about $0.45 an hour, or about $290 a month if left running (droplets bill per second); check the
current price list before you start, and destroy it when you are done.

```sh
cd perf/terraform
export DIGITALOCEAN_TOKEN=...            # a token with write access
cat > terraform.tfvars <<'EOF'
ssh_key_fingerprints = ["aa:bb:..."]     # doctl compute ssh-key list
admin_cidrs          = ["203.0.113.7/32"] # your address
superuser_password   = "a-long-random-password"
git_ref              = "main"
EOF
terraform init && terraform apply
```

First boot takes about 15 minutes: the API nodes build Losergrid from `git_ref`, and the Cassandra
nodes join one at a time. Each droplet writes `/root/READY` when done and logs to
`/var/log/losergrid-perf.log`. Then:

```sh
ssh root@$(terraform output -raw loadgen_ip)
cd /opt/losergrid && source /root/perf.env
LG_SUPERUSER_PASSWORD=... RESTAURANTS=1000000 USERS=100000 FOLLOWS=20 SEED_VUS=128 perf/run.sh seed
export SESSION=do-$(date +%Y%m%d)
perf/run.sh baseline
MIX=read-heavy  RATES="250 500 1000 2000 4000" DURATION=5m WARMUP=2m perf/run.sh sweep
MIX=write-heavy RATES="250 500 1000 2000"      DURATION=5m WARMUP=2m perf/run.sh sweep
perf/run.sh opcost
MIX=balanced RATE=1000 DURATION=4h WARMUP=10m perf/run.sh run     # soak
perf/run.sh cassandra-stats
perf/run.sh report
```

Copy the results home and tear down:

```sh
scp -r root@$(terraform output -raw loadgen_ip):/opt/losergrid/perf/results/$SESSION ../results/
terraform destroy
```

Watch it live with `$(terraform output -raw tunnel)` and open http://localhost:3000 (the Losergrid
Overview dashboard). Keep an eye on the load generator's own CPU: if it is busy, the numbers
measure k6, not Losergrid.

## A test plan that answers what Cassandra people ask

| Question | Run |
|---|---|
| Where does it saturate? | `sweep` per mix; the report's latency-vs-throughput chart |
| What does one API call cost Cassandra? | `opcost`: CQL, search and NATS calls per request, per operation |
| What does Losergrid add over raw Cassandra? | `baseline` + `opcost`: the overhead table |
| Does it scale out? | Repeat a sweep with `cassandra_nodes = 6` (and more API nodes); compare peak throughput per node |
| What happens when a node dies? | During a long `run`, `ssh` to a Cassandra node and `docker stop cassandra`, then start it again; note the times in `environment.md`. The time series show errors, p99 and indexer lag around the event |
| Compaction, repair and GC over time? | A 4–8 hour `run`; run `nodetool repair` in the middle |
| Hot or oversized partitions? | `cassandra-stats` after the soak: the partition-size table |
| Is the data set bigger than memory? | Seed at least 50–100 GB per node before measuring (about 300 bytes per restaurant plus indexes) |

Publish the whole `results/<session>` folder with the report, and the exact `terraform.tfvars`
(without the password), so anyone can rerun it.

## Settings

| Variable | Default | Used by |
|---|---|---|
| `LG_URLS` | `http://host.docker.internal:8080` | all: comma-separated API base URLs, used round-robin |
| `LG_SUPERUSER`, `LG_SUPERUSER_PASSWORD` | `superuser` / `superuser` | `seed` |
| `RESTAURANTS`, `USERS`, `FOLLOWS`, `SEED_VUS` | 10000, 1000, 10, 32 | `seed` |
| `SESSION` | current time | results folder name |
| `MIX`, `RATE`, `DURATION`, `WARMUP` | `read-heavy`, 100, `2m`, `30s` | `run`, `sweep` |
| `RATES` | `25 50 100 200 400` | `sweep` |
| `OPS`, `OPCOST_RATE`, `OPCOST_DURATION`, `OPCOST_WARMUP`, `OPCOST_PAUSE` | all operations, 20, `1m`, `15s`, 30 (s) | `opcost` |
| `VUS`, `MAX_VUS` | rate, 4 × rate | k6 virtual users available to keep up the rate |
| `SKEW` | 3 | key distribution |
| `BASELINE_OPS`, `BASELINE_THREADS`, `BASELINE_RF`, `BASELINE_CL`, `BASELINE_NODES` | 200000, 32, 1, `LOCAL_QUORUM`, local | `baseline` |
| `CASSANDRA_EXEC` | `docker compose exec -T cassandra` | `baseline`, `cassandra-stats` |
| `PROM_URL` | `http://localhost:9090` | `report` |
| `ENVIRONMENT_FILE` | none | copied into the session as `environment.md` and shown in the report |
