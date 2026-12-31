# syntax=docker/dockerfile:1
FROM node:24-alpine AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY proto/ /src/proto/
COPY web/ ./
RUN npm run build

FROM gradle:9-jdk25 AS build
WORKDIR /src
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
# Gradle downloads the libraries and the compilers only when it has sources, so this layer builds an empty application.
RUN mkdir -p src/main/kotlin proto \
    && echo 'fun main() {}' > src/main/kotlin/App.kt \
    && echo 'syntax = "proto3"; message Empty {} service Warm { rpc Up(Empty) returns (Empty); }' > proto/warm.proto \
    && gradle bootJar -q --no-daemon \
    && rm -rf src proto build
COPY proto ./proto
COPY src/main ./src/main
# Offline: a change of the sources downloads nothing.
RUN gradle bootJar -q --no-daemon --offline

# Front-end image: docker build --target frontend -t mayday-frontend .
FROM nginxinc/nginx-unprivileged:1.29-alpine AS frontend
COPY web/nginx/ /etc/nginx/templates/
COPY --from=web /src/web/dist /usr/share/nginx/html
ENV MAYDAY_WEB_CLIENT_ID=mayday-web MAYDAY_WEB_SCOPE="openid profile email mayday.read mayday.write mayday.admin"
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1

# Back-end image (default target)
FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S mayday && adduser -S -G mayday -u 10001 mayday && mkdir -p /data && chown 10001:mayday /data
COPY --from=build /src/build/libs/mayday.jar /opt/mayday/mayday.jar
USER 10001
ENV PORT=8080 MAYDAY_GRPC_PORT=9090 MAYDAY_DATA_DIR=/data
EXPOSE 8080 9090
VOLUME /data
HEALTHCHECK --interval=15s --timeout=3s --start-period=30s CMD wget -qO- http://127.0.0.1:8080/readyz || exit 1
ENTRYPOINT ["java", "-XX:+UseZGC", "-XX:MaxRAMPercentage=75", "-jar", "/opt/mayday/mayday.jar"]
