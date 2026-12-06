#!/bin/sh
# test-servers.sh start|stop: one Keycloak and one PostgreSQL for all test processes. start replaces servers of an earlier run.
set -e
cd "$(dirname "$0")/.."
SERVERS="mayday-test-keycloak mayday-test-postgres"
image() {
  v=$(grep -ho 'IMAGE = "[^"]*"' "src/test/kotlin/mayday/shared/infrastructure/testcontainers/$1.kt" | cut -d'"' -f2)
  [ -n "$v" ] || { echo "$1.kt has no IMAGE constant" >&2; exit 1; }
  echo "$v"
}
stop() {
  docker rm -f $SERVERS > /dev/null 2>&1 || true
}
case "$1" in
  start)
    keycloak=$(image Keycloak)
    postgres=$(image Postgres)
    stop
    docker run -d --name mayday-test-keycloak -p 127.0.0.1:8180:8080 \
      -e KC_BOOTSTRAP_ADMIN_USERNAME=admin -e KC_BOOTSTRAP_ADMIN_PASSWORD=admin \
      -v "$PWD/src/test/resources/keycloak:/opt/keycloak/data/import:ro" "$keycloak" start-dev --import-realm > /dev/null
    docker run -d --name mayday-test-postgres -p 127.0.0.1:5432:5432 \
      -e POSTGRES_USER=mayday -e POSTGRES_PASSWORD=mayday -e POSTGRES_DB=mayday \
      "$postgres" -c fsync=off -c max_connections=500 > /dev/null
    ;;
  stop) stop ;;
  *) echo "usage: $0 start|stop" >&2; exit 2 ;;
esac
