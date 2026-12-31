# syntax=docker/dockerfile:1
# Acme Shop, the demo application that Mayday monitors. Build context: the repository root (for load/LoadGen.java).
#   docker build -f acme-shop/Dockerfile -t acme-shop:local .
FROM gradle:9-jdk25 AS build
WORKDIR /src/acme-shop
COPY acme-shop/build.gradle.kts acme-shop/gradle.properties ./
# The image needs no tests, so no Mayday build: settings without the composite build of settings.gradle.kts.
# Gradle downloads the libraries only when it has a source to compile, so this layer compiles an empty main function.
RUN printf 'rootProject.name = "acme-shop"\n' > settings.gradle.kts \
    && mkdir -p src/main/kotlin && echo 'fun main() {}' > src/main/kotlin/Main.kt \
    && gradle installDist -q --no-daemon \
    && rm -rf src build
COPY acme-shop/src/main ./src/main
# Offline: a change of the sources downloads nothing.
RUN gradle installDist -q --no-daemon --offline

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
