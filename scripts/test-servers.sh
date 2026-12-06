#!/bin/sh
# One Keycloak and one PostgreSQL for all test processes. Running servers stay; a new image or test realm replaces them.
set -e
cd "$(dirname "$0")/.."
image() {
  v=$(grep -ho 'IMAGE = "[^"]*"' "src/test/kotlin/mayday/shared/infrastructure/testcontainers/$1.kt" | cut -d'"' -f2)
  [ -n "$v" ] || { echo "$1.kt has no IMAGE constant" >&2; exit 1; }
  echo "$v"
}
# start <name> <version> <docker run arguments...>: keeps the container when it runs with the same version.
start() {
  name=$1 version=$2
  shift 2
  [ "$(docker inspect -f '{{.State.Running}} {{index .Config.Labels "version"}}' "$name" 2>/dev/null)" = "true $version" ] && return
  docker rm -f "$name" > /dev/null 2>&1 || true
  docker run -d --name "$name" --label "version=$version" "$@" > /dev/null
}
keycloak=$(image Keycloak)
postgres=$(image Postgres)
realm=$(cksum < src/test/resources/keycloak/mayday-realm.json | cut -d' ' -f1)
start mayday-test-keycloak "$keycloak-$realm" -p 127.0.0.1:58180:8080 \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=admin -e KC_BOOTSTRAP_ADMIN_PASSWORD=admin \
  -v "$PWD/src/test/resources/keycloak:/opt/keycloak/data/import:ro" "$keycloak" start-dev --import-realm
start mayday-test-postgres "$postgres" -p 127.0.0.1:55432:5432 \
  -e POSTGRES_USER=mayday -e POSTGRES_PASSWORD=mayday -e POSTGRES_DB=mayday \
  "$postgres" -c fsync=off -c max_connections=500
