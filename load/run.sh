#!/usr/bin/env bash
# Repeatable load test. The app runs as one pod-sized container (CPUS, MEM) next to PostgreSQL, Keycloak, the front-end and Envoy.
# The generator reaches it through Envoy, as a browser does, and signs in at Keycloak with one account for each virtual user.
# Every run starts from the same seeded database (a PostgreSQL template), so results are comparable.
#
# The app runs one GC cycle every 5 s (test only), so the live set gives memory per user.
# The generator runs in its own container on the same Docker network: no host port proxy between it and Envoy, and one kernel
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
NET=mayday-load DB=mayday-load-db APP=mayday-load-app KEYCLOAK=mayday-load-keycloak FRONTEND=mayday-load-frontend GATEWAY=mayday-load-gateway SOCKETS=mayday-load-sockets
ISSUER=http://localhost:8081/realms/mayday TOKEN_PATH=/realms/mayday/protocol/openid-connect/token KEYCLOAK_PORT=$((PORT + 3))
PG="docker exec $DB psql -U mayday -qAt"
JAR=build/libs/mayday.jar

if [ -n "${STOP:-}" ]; then docker rm -f $APP $DB $KEYCLOAK $FRONTEND $GATEWAY $SOCKETS >/dev/null 2>&1 || true; exit 0; fi
[ -f $JAR ] || { echo "build the jar first: make build"; exit 1; }
mkdir -p "$OUT" build/load/gen
javac --release 25 -d build/load/gen "${LOADGEN:-load/LoadGen.java}"

docker network inspect $NET >/dev/null 2>&1 || docker network create $NET >/dev/null
if ! docker ps --format '{{.Names}}' | grep -qx $DB; then
  docker rm -f $DB >/dev/null 2>&1 || true
  docker run -d --name $DB --network $NET --cpus 4 --memory 3g --shm-size 1g -p 127.0.0.1:25432:5432 \
    -e POSTGRES_DB=postgres -e POSTGRES_USER=mayday -e POSTGRES_PASSWORD=mayday -v mayday-load-pg:/var/lib/postgresql \
    postgres:18-alpine -c max_connections=300 -c shared_buffers=768MB -c effective_cache_size=2GB -c work_mem=8MB \
    -c shared_preload_libraries=pg_stat_statements -c pg_stat_statements.track=all >/dev/null
  until docker exec $DB pg_isready -U mayday -d postgres >/dev/null 2>&1; do sleep 1; done
fi

# Keycloak, the front-end and Envoy of compose.yaml, new for each run. Envoy finds them and the app by the host names of compose.yaml.
docker build -q --target frontend -t mayday-frontend:load . >/dev/null
docker rm -f $KEYCLOAK $FRONTEND $GATEWAY $SOCKETS >/dev/null 2>&1 || true
docker run -d --name $KEYCLOAK --network $NET --network-alias keycloak -p 127.0.0.1:$KEYCLOAK_PORT:8081 \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=admin -e KC_BOOTSTRAP_ADMIN_PASSWORD=admin -e KC_HOSTNAME=http://localhost:8081 -e KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true \
  -v "$PWD/local/keycloak":/opt/keycloak/data/import:ro quay.io/keycloak/keycloak:26.8.2 start-dev --import-realm --http-port=8081 >/dev/null
docker run -d --name $FRONTEND --network $NET --network-alias frontend -e MAYDAY_OIDC_ISSUER=$ISSUER mayday-frontend:load >/dev/null
for _ in $(seq 1 120); do curl -sf -o /dev/null http://127.0.0.1:$KEYCLOAK_PORT/realms/mayday && break; sleep 1; done
curl -sSf -o /dev/null http://127.0.0.1:$KEYCLOAK_PORT/realms/mayday || { docker logs --tail 50 $KEYCLOAK; echo "Keycloak did not become ready"; exit 1; }
# The fallback of envoy.yaml, a Mayday on the host, must never answer the load test.
docker run -d --name $GATEWAY --network $NET --add-host host.docker.internal:127.0.0.1 -p 127.0.0.1:$((PORT + 2)):8080 \
  -v "$PWD/local/envoy/envoy.yaml":/etc/envoy/envoy.yaml:ro envoyproxy/envoy:distroless-v1.40.2 -c /etc/envoy/envoy.yaml >/dev/null

start_app() { # $1 = database name
  docker rm -f $APP >/dev/null 2>&1 || true
  docker run -d --name $APP --network $NET --network-alias mayday --cpus "$CPUS" --memory "$MEM" -p 127.0.0.1:$PORT:8080 -p 127.0.0.1:$((PORT + 1)):9091 \
    -v "$PWD/build/libs":/opt/mayday:ro -e PORT=8080 -e MAYDAY_PUBLIC_URL=http://localhost:8080 \
    -e MAYDAY_DATABASE_URL=postgresql://$DB:5432/$1 -e MAYDAY_DATABASE_USER=mayday -e MAYDAY_DATABASE_PASSWORD=mayday \
    -e MAYDAY_DATABASE_POOL="$POOL" -e MAYDAY_SECRET_KEY=load-test-secret-key-0123456789abcdef0123456789 \
    -e SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=$ISSUER \
    -e SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI=http://$KEYCLOAK:8081/realms/mayday/protocol/openid-connect/certs \
    -e MAYDAY_DEMO=true -e MAYDAY_OTEL_CAPTURE_CONTENT=false \
    "${APP_IMAGE:-eclipse-temurin:25-jre-alpine}" java -XX:+UseZGC -XX:MaxRAMPercentage=75 -XX:ZCollectionInterval=5 -jar /opt/mayday/mayday.jar >/dev/null
  for _ in $(seq 1 120); do curl -sf http://127.0.0.1:$PORT/readyz >/dev/null && return; sleep 1; done
  docker logs --tail 50 $APP; echo "app did not become ready"; exit 1
}

intake() { # $1 = count; alerts through the public intake (dedup, incidents, escalation, events, audit)
  local token; token=$(curl -sSf -d grant_type=password -d client_id=mayday-load -d username=admin -d password=admin-password \
    http://127.0.0.1:$KEYCLOAK_PORT$TOKEN_PATH | sed 's/.*"access_token":"\([^"]*\)".*/\1/')
  local teams=(checkout billing sre identity) sevs=(SEV1 SEV2 SEV3 SEV3 SEV4 SEV4 SEV4 SEV5)
  for i in $(seq 1 "$1"); do
    echo "{\"title\":\"Seed alert $i on svc-$((i%50))\",\"team\":\"${teams[$((i%4))]}\",\"severity\":\"${sevs[$((i%8))]}\",\"source\":\"prometheus\",\"fingerprint\":\"seed-$i\",\"labels\":{\"service\":\"svc-$((i%50))\"}}"
  done | tr '\n' '\0' | xargs -0 -P 16 -I{} curl -sSf -o /dev/null -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -H 'X-Requested-With: mayday' -d {} http://127.0.0.1:$PORT/api/v1/alerts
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
# Envoy checks the health of the app every 2 s. The first call through it must reach the app.
for i in $(seq 1 30); do
  printf '\0\0\0\0\0' | curl -s -H 'Content-Type: application/grpc-web+proto' --data-binary @- http://127.0.0.1:$((PORT + 2))/mayday.v1.AuthService/GetAuthConfig | grep -aq 'grpc-status:0' && break
  [ "$i" -lt 30 ] || { docker logs --tail 50 $GATEWAY; echo "Envoy does not reach the app"; exit 1; }
  sleep 1
done
$PG -d mayday -c "create extension if not exists pg_stat_statements" -c "select pg_stat_statements_reset()" >/dev/null

# HISTO=1 (with APP_IMAGE=gradle:9-jdk25, which has jcmd): heap histograms of live objects before the ramp and in steady state.
if [ -n "${HISTO:-}" ]; then
  docker exec $APP jcmd 1 GC.class_histogram > "$OUT/histo-idle.txt" 2>&1 || true
  (sleep $((RAMP + DURATION / 2 - 15)); docker exec $APP jcmd 1 GC.class_histogram > "$OUT/histo-steady.txt" 2>&1) &
fi
# Sockets on Envoy: established connections of the users, every 10 s. Envoy holds a few HTTP/2 connections to the app for all of them.
docker run --rm --name $SOCKETS --network container:$GATEWAY eclipse-temurin:25-jre-alpine \
  sh -c 'while sleep 10; do echo "$(date +%s),$(netstat -tn | grep -c ":8080 .*ESTABLISHED")"; done' > "$OUT/sockets.csv" 2>/dev/null & SOCKETS_PID=$!
(docker stats --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' $APP $GATEWAY $DB | sed -u 's/\x1b\[[0-9;]*[A-Za-z]//g' > "$OUT/docker-stats.csv") & STATS=$!

set +e
# shellcheck disable=SC2086
docker run --rm --name mayday-load-gen --network $NET --cpus "${GEN_CPUS:-4}" --memory "${GEN_MEM:-4g}" \
  -v "$PWD/build/load/gen":/gen:ro -v "$PWD/$OUT":/out eclipse-temurin:25-jre \
  java -Xmx3g -XX:+UseZGC -Djdk.httpclient.keepalive.timeout=900 -cp /gen LoadGen --base http://$GATEWAY:8080 --token-url http://$KEYCLOAK:8081$TOKEN_PATH --metrics http://$APP:9091/metrics \
  --users "$USERS" --ramp "$RAMP" --duration "$DURATION" --burst "$BURST" --session "$SESSION" --out /out/loadgen.json $GATE | tee "$OUT/loadgen.txt"
RC=${PIPESTATUS[0]}
set -e
kill $STATS $SOCKETS_PID 2>/dev/null || true
docker rm -f $SOCKETS >/dev/null 2>&1 || true
curl -s http://127.0.0.1:$((PORT + 1))/metrics > "$OUT/metrics.txt" || true
$PG -d mayday -c "select round(total_exec_time) total_ms, calls, round(mean_exec_time::numeric, 2) mean_ms, left(regexp_replace(query, '\s+', ' ', 'g'), 120) from pg_stat_statements order by total_exec_time desc limit 10" > "$OUT/pg-top.txt"
docker logs $APP > "$OUT/app.log" 2>&1
echo "results in $OUT (exit $RC)"
exit $RC
