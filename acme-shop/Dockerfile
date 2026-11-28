# syntax=docker/dockerfile:1
# Acme Shop, the demo application that Mayday monitors. Build context: the repository root (for load/LoadGen.java).
#   docker build -f acme-shop/Dockerfile -t acme-shop:local .
FROM gradle:9-jdk25 AS build
WORKDIR /src/acme-shop
COPY acme-shop/build.gradle.kts ./
# The image needs no tests, so no Mayday build: settings without the composite build of settings.gradle.kts.
RUN printf 'rootProject.name = "acme-shop"\n' > settings.gradle.kts && gradle compileKotlin -q --no-daemon > /dev/null 2>&1 || true
COPY acme-shop/src ./src
RUN gradle installDist -x test -q --no-daemon

# LoadGen of Mayday's load test, unchanged, for the demo load.
FROM gradle:9-jdk25 AS loadgen
COPY load/LoadGen.java /src/LoadGen.java
RUN javac --release 25 -d /out /src/LoadGen.java

FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S acme && adduser -S -G acme -u 10002 acme
COPY --from=build /src/acme-shop/build/install/acme-shop /opt/acme-shop
COPY --from=loadgen /out /opt/acme-shop/loadgen
USER 10002
EXPOSE 8090
HEALTHCHECK --interval=15s --timeout=3s --start-period=20s CMD wget -qO- http://127.0.0.1:8090/api/state > /dev/null || exit 1
ENTRYPOINT ["/opt/acme-shop/bin/acme-shop"]
