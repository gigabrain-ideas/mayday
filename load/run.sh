#!/usr/bin/env bash
# Repeatable load test. The app runs as one pod-sized container (CPUS, MEM) next to PostgreSQL and the generator container.
# Every run starts from the same seeded database (a PostgreSQL template), so results are comparable.
#
# The app runs one GC cycle every 5 s (test only), so the live set gives memory per user.
# The generator runs in its own container on the same Docker network: no host port proxy between it and the app, and one kernel
# clock for event delays. Each virtual user has its own connections, and sessions end and start again (SESSION, mean seconds).
#
#   load/run.sh                       1,000 users, 60 s ramp, 300 s hold, outage seed, burst of 200 alerts
#   BURST=0 load/run.sh               no burst
#   STOP=1 load/run.sh                remove the containers (the seed volume stays)
set -euo pipefail
cd "$(dirname "$0")/.."

USERS=${USERS:-1000} RAMP=${RAMP:-60} DURATION=${DURATION:-300} SEED=${SEED:-outage} BURST=${BURST:-200} SESSION=${SESSION:-900}
CPUS=${CPUS:-2} MEM=${MEM:-2g} POOL=${POOL:-20} PORT=${PORT:-18080}
GATE=${GATE---gate-p95 50 --gate-p99 200 --gate-errors 0.1}
OUT=${OUT:-build/load/$(date +%Y%m%d-%H%M%S)-u$USERS-$SEED}
NET=mayday-load DB=mayday-load-db APP=mayday-load-app PG="docker exec $DB psql -U mayday -qAt"
JAR=build/libs/mayday.jar

if [ -n "${STOP:-}" ]; then docker rm -f $APP $DB >/dev/null 2>&1 || true; exit 0; fi
[ -f $JAR ] || { echo "build the jar first: make build"; exit 1; }
mkdir -p "$OUT"

docker network inspect $NET >/dev/null 2>&1 || docker network create $NET >/dev/null
if ! docker ps --format '{{.Names}}' | grep -qx $DB; then
  docker rm -f $DB >/dev/null 2>&1 || true
  docker run -d --name $DB --network $NET --cpus 4 --memory 3g --shm-size 1g -p 127.0.0.1:25432:5432 \
    -e POSTGRES_DB=postgres -e POSTGRES_USER=mayday -e POSTGRES_PASSWORD=mayday -v mayday-load-pg:/var/lib/postgresql \
    postgres:18-alpine -c max_connections=300 -c shared_buffers=768MB -c effective_cache_size=2GB -c work_mem=8MB \
    -c shared_preload_libraries=pg_stat_statements -c pg_stat_statements.track=all >/dev/null
  until docker exec $DB pg_isready -U mayday -d postgres >/dev/null 2>&1; do sleep 1; done
fi

start_app() { # $1 = database name
  docker rm -f $APP >/dev/null 2>&1 || true
  docker run -d --name $APP --network $NET --cpus "$CPUS" --memory "$MEM" -p 127.0.0.1:$PORT:8080 -p 127.0.0.1:$((PORT + 1)):9091 \
    -v "$PWD/build/libs":/opt/mayday:ro -e PORT=8080 -e MAYDAY_PUBLIC_URL=http://localhost:$PORT \
    -e MAYDAY_DATABASE_URL=postgresql://$DB:5432/$1 -e MAYDAY_DATABASE_USER=mayday -e MAYDAY_DATABASE_PASSWORD=mayday \
    -e MAYDAY_DATABASE_POOL="$POOL" -e MAYDAY_SECRET_KEY=load-test-secret-key-0123456789abcdef0123456789 \
    -e MAYDAY_DEMO=true -e MAYDAY_DEV_LOGIN=true -e MAYDAY_AUTH_RATE_PER_MINUTE=10000000 -e MAYDAY_DATA_DIR=none -e MAYDAY_OTEL_CAPTURE_CONTENT=false \
    "${APP_IMAGE:-eclipse-temurin:25-jre-alpine}" java -XX:+UseZGC -XX:MaxRAMPercentage=75 -XX:ZCollectionInterval=5 -jar /opt/mayday/mayday.jar >/dev/null
  for _ in $(seq 1 120); do curl -sf http://127.0.0.1:$PORT/readyz >/dev/null && return; sleep 1; done
  docker logs --tail 50 $APP; echo "app did not become ready"; exit 1
}

intake() { # $1 = count; alerts through the public intake (dedup, incidents, escalation, events, audit)
  local jar; jar=$(mktemp); curl -sSf -c "$jar" -o /dev/null -H 'Content-Type: application/json' -H 'X-Requested-With: mayday' \
    -d '{"email":"admin@example.com"}' http://127.0.0.1:$PORT/auth/dev-login
  local teams=(checkout billing sre identity) sevs=(SEV1 SEV2 SEV3 SEV3 SEV4 SEV4 SEV4 SEV5)
  for i in $(seq 1 "$1"); do
    echo "{\"title\":\"Seed alert $i on svc-$((i%50))\",\"team\":\"${teams[$((i%4))]}\",\"severity\":\"${sevs[$((i%8))]}\",\"source\":\"prometheus\",\"fingerprint\":\"seed-$i\",\"labels\":{\"service\":\"svc-$((i%50))\"}}"
  done | tr '\n' '\0' | xargs -0 -P 16 -I{} curl -sSf -o /dev/null -b "$jar" -H 'Content-Type: application/json' -H 'X-Requested-With: mayday' -d {} http://127.0.0.1:$PORT/api/v1/alerts
  rm -f "$jar"
}

# The name holds the checksum of the seed, so a changed seed makes a new template.
TEMPLATE=mayday_seed_${SEED}_$(cksum < load/seed.sql | cut -d' ' -f1)
if [ -z "$($PG -d postgres -c "select 1 from pg_database where datname='$TEMPLATE'")" ]; then
  echo "seeding $TEMPLATE (once)"
  # The template gets its name last, so a run that stops halfway leaves no template.
  $PG -d postgres -c "drop database if exists ${TEMPLATE}_new with (force)" -c "create database ${TEMPLATE}_new"
  start_app "${TEMPLATE}_new"
  docker exec -i $DB psql -U mayday -d "${TEMPLATE}_new" -q -v ON_ERROR_STOP=1 < load/seed.sql >/dev/null
  [ "$SEED" = outage ] && intake 2000
  docker rm -f $APP >/dev/null
  $PG -d postgres -c "alter database ${TEMPLATE}_new rename to $TEMPLATE"
fi

$PG -d postgres -c "drop database if exists mayday with (force)" -c "create database mayday template $TEMPLATE"
start_app mayday
$PG -d mayday -c "create extension if not exists pg_stat_statements" -c "select pg_stat_statements_reset()" >/dev/null

# HISTO=1 (with APP_IMAGE=gradle:9-jdk25, which has jcmd): heap histograms of live objects before the ramp and in steady state.
if [ -n "${HISTO:-}" ]; then
  docker exec $APP jcmd 1 GC.class_histogram > "$OUT/histo-idle.txt" 2>&1 || true
  (sleep $((RAMP + DURATION / 2 - 15)); docker exec $APP jcmd 1 GC.class_histogram > "$OUT/histo-steady.txt" 2>&1) &
fi
# Sockets on the app: established connections to the HTTP port, every 10 s.
(while sleep 10; do echo "$(date +%s),$(docker exec $APP sh -c 'netstat -tn 2>/dev/null | grep -c ":8080 .*ESTABLISHED"' 2>/dev/null)"; done > "$OUT/sockets.csv") & SOCKETS=$!
(docker stats --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' $APP $DB | sed -u 's/\x1b\[[0-9;]*[A-Za-z]//g' > "$OUT/docker-stats.csv") & STATS=$!

set +e
mkdir -p build/load/gen
javac --release 25 -d build/load/gen "${LOADGEN:-load/LoadGen.java}" || exit 1
# shellcheck disable=SC2086
docker run --rm --name mayday-load-gen --network $NET --cpus "${GEN_CPUS:-4}" --memory "${GEN_MEM:-4g}" \
  -v "$PWD/build/load/gen":/gen:ro -v "$PWD/$OUT":/out eclipse-temurin:25-jre \
  java -Xmx3g -XX:+UseZGC -Djdk.httpclient.keepalive.timeout=900 -cp /gen LoadGen --base http://$APP:8080 --metrics http://$APP:9091/metrics \
  --users "$USERS" --ramp "$RAMP" --duration "$DURATION" --burst "$BURST" --session "$SESSION" --out /out/loadgen.json $GATE | tee "$OUT/loadgen.txt"
RC=${PIPESTATUS[0]}
set -e
kill $STATS $SOCKETS 2>/dev/null || true
curl -s http://127.0.0.1:$((PORT + 1))/metrics > "$OUT/metrics.txt" || true
$PG -d mayday -c "select round(total_exec_time) total_ms, calls, round(mean_exec_time::numeric, 2) mean_ms, left(regexp_replace(query, '\s+', ' ', 'g'), 120) from pg_stat_statements order by total_exec_time desc limit 10" > "$OUT/pg-top.txt"
docker logs $APP > "$OUT/app.log" 2>&1
echo "results in $OUT (exit $RC)"
exit $RC
