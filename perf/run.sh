#!/usr/bin/env bash
# Losergrid performance harness. See perf/README.md.
#
#   perf/run.sh seed                 load a data set and write results/tenant.json
#   perf/run.sh run                  one workload run at a fixed rate
#   perf/run.sh sweep                the same mix at rising rates (saturation curve)
#   perf/run.sh opcost               each operation alone (cost per request)
#   perf/run.sh baseline             raw Cassandra with cassandra-stress (no Losergrid)
#   perf/run.sh cassandra-stats      nodetool table statistics and partition histograms
#   perf/run.sh report [dir]         build results/<session>/report.html
#
# All settings are environment variables; the defaults suit the local Docker Compose stack.
set -euo pipefail

PERF_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RESULTS="$PERF_DIR/results"
SESSION="${SESSION:-$(date +%Y%m%d-%H%M)}"
SESSION_DIR="$RESULTS/$SESSION"

LG_URLS="${LG_URLS:-http://host.docker.internal:8080}"
PROM_URL="${PROM_URL:-http://localhost:9090}"
K6_IMAGE="${K6_IMAGE:-grafana/k6:1.4.2}"
# How to run a command on a Cassandra node. Remote example:
#   CASSANDRA_EXEC="ssh root@10.10.0.2 docker exec -i cassandra"
CASSANDRA_EXEC="${CASSANDRA_EXEC:-docker compose -f $PERF_DIR/../docker-compose.yml exec -T cassandra}"
KEYSPACE="${KEYSPACE:-losergrid}"

MIX="${MIX:-read-heavy}"
RATE="${RATE:-100}"
DURATION="${DURATION:-2m}"
WARMUP="${WARMUP:-30s}"
RATES="${RATES:-25 50 100 200 400}"
OPS="${OPS:-get query create update connect connections activity feed}"
OPCOST_RATE="${OPCOST_RATE:-20}"
OPCOST_DURATION="${OPCOST_DURATION:-1m}"
# OPCOST_PAUSE (seconds, default 30) separates the op-cost runs.

die() { echo "error: $*" >&2; exit 1; }

k6() {
  # Results are written under /perf/results inside the container.
  docker run --rm -i \
    --add-host=host.docker.internal:host-gateway \
    -v "$PERF_DIR:/perf" -w /perf \
    -e LG_URLS="$LG_URLS" \
    -e LG_SUPERUSER="${LG_SUPERUSER:-superuser}" \
    -e LG_SUPERUSER_PASSWORD="${LG_SUPERUSER_PASSWORD:-superuser}" \
    -e TENANT_FILE=/perf/results/tenant.json \
    -e RESTAURANTS -e USERS -e FOLLOWS -e SEED_VUS -e SEED_MAX_DURATION -e ORG -e APP \
    -e K6_IMAGE="$K6_IMAGE" -e MIX -e RATE -e DURATION -e WARMUP -e VUS -e MAX_VUS -e SKEW -e LABEL -e RUN_DIR \
    "$K6_IMAGE" run --quiet "$@"
}

need_tenant() {
  [[ -f "$RESULTS/tenant.json" ]] || die "no results/tenant.json: run 'perf/run.sh seed' first"
}

# One workload run into $SESSION_DIR/$1.
run_one() {
  local name="$1"
  mkdir -p "$SESSION_DIR/$name"
  if [[ -n "${ENVIRONMENT_FILE:-}" && ! -f "$SESSION_DIR/environment.md" ]]; then
    cp "$ENVIRONMENT_FILE" "$SESSION_DIR/environment.md"
  fi
  export MIX RATE DURATION WARMUP
  echo "== $name: $MIX at $RATE/s, $WARMUP warm-up + $DURATION"
  # A failing run (for example past saturation) must not stop a sweep: warn and go on.
  local rc=0
  RUN_DIR="/perf/results/$SESSION/$name" k6 k6/workload.js || rc=$?
  if (( rc != 0 )); then echo "warning: k6 exited with $rc for $name" >&2; fi
  return 0
}

case "${1:-}" in
  seed)
    mkdir -p "$RESULTS"
    k6 k6/seed.js
    ;;

  run)
    need_tenant
    export MIX RATE DURATION WARMUP
    run_one "${NAME:-run-$MIX-$RATE}"
    ;;

  sweep)
    need_tenant
    export MIX DURATION WARMUP
    for r in $RATES; do
      RATE="$r" run_one "sweep-$MIX-$(printf '%05d' "$r")"
    done
    ;;

  opcost)
    need_tenant
    for op in $OPS; do
      MIX="only:$op" RATE="$OPCOST_RATE" DURATION="$OPCOST_DURATION" WARMUP="${OPCOST_WARMUP:-15s}" \
        run_one "opcost-$op"
      # Let background work (indexing, fan-out) drain so it is not counted for the next op.
      sleep "${OPCOST_PAUSE:-30}"
    done
    ;;

  baseline)
    # cassandra-stress against its own keyspace (keyspace1), so Losergrid data is not touched.
    # Same idea as the API runs: a fixed rate, then the latency it achieved.
    mkdir -p "$SESSION_DIR/baseline"
    n="${BASELINE_OPS:-200000}"
    threads="${BASELINE_THREADS:-32}"
    for mode in write read; do
      echo "== baseline: cassandra-stress $mode n=$n threads=$threads"
      $CASSANDRA_EXEC /opt/cassandra/tools/bin/cassandra-stress "$mode" n="$n" \
        cl="${BASELINE_CL:-LOCAL_QUORUM}" -rate threads="$threads" \
        -schema "replication(factor=${BASELINE_RF:-1})" -mode native cql3 -log level=minimal \
        ${BASELINE_NODES:+-node "$BASELINE_NODES"} \
        | tee "$SESSION_DIR/baseline/$mode.txt" | grep -E 'Op rate|Latency (mean|median|99th|99.9th|max)' || true
    done
    ;;

  cassandra-stats)
    mkdir -p "$SESSION_DIR/cassandra"
    # Histograms only cover SSTables: flush memtables first so recent writes are counted.
    $CASSANDRA_EXEC nodetool flush "$KEYSPACE"
    $CASSANDRA_EXEC nodetool tablestats "$KEYSPACE" > "$SESSION_DIR/cassandra/tablestats.txt"
    for t in ${TABLES:-entities_by_id entities_by_unique_key collection_members graph_edges_out graph_edges_in feed_entries}; do
      $CASSANDRA_EXEC nodetool tablehistograms "$KEYSPACE" "$t" > "$SESSION_DIR/cassandra/hist-$t.txt" 2>&1 || true
    done
    $CASSANDRA_EXEC nodetool status > "$SESSION_DIR/cassandra/status.txt" 2>&1 || true
    echo "wrote $SESSION_DIR/cassandra/"
    ;;

  report)
    dir="${2:-$SESSION_DIR}"
    [[ -d "$dir" ]] || die "no such results directory: $dir"
    if command -v node >/dev/null; then
      PROM_URL="$PROM_URL" node "$PERF_DIR/report/report.mjs" "$dir"
    else
      docker run --rm --add-host=host.docker.internal:host-gateway -v "$PERF_DIR:/perf" \
        -e PROM_URL="${PROM_URL/localhost/host.docker.internal}" node:24-alpine \
        node /perf/report/report.mjs "/perf/results/${dir#"$RESULTS/"}"
    fi
    ;;

  *)
    sed -n '2,13p' "$0"
    exit 1
    ;;
esac
