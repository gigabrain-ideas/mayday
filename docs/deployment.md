# Deployment

Mayday has three parts:

- The back-end: a Spring Boot jar (`build/libs/mayday.jar`) on Tomcat. It needs Java 21 or later (the container image includes Java 25). PostgreSQL is optional.
- Envoy in front of the back-end (`local/envoy/envoy.yaml`, Helm `files/envoy.yaml`). It turns gRPC-Web into native gRPC, checks the Keycloak token and applies RBAC. In Kubernetes it is a sidecar in each Mayday pod and accepts only mTLS from the Gateway.
- The front-end: nginx with the web interface (Dockerfile target `frontend`). It serves the page headers and `/config.json` (the sign-in settings). It runs in its own pods, so the web interface stays reachable and shows an error when the back-end is down.

```mermaid
flowchart LR
  B[Browser, agents, tools] -->|HTTPS| GW[Gateway of the cluster<br/>one host, path split]
  GW -->|"/ (all other paths)"| FE[Front-end pods<br/>nginx]
  GW -->|"mTLS: /mayday.v1.*, /api, /scim, /telemetry, /mcp"| E
  subgraph pod[Mayday pod]
    E[Envoy sidecar<br/>gRPC-Web, JWT, RBAC] -->|127.0.0.1:9090 gRPC| M[Mayday]
    E -->|127.0.0.1:8080 HTTP| M
  end
  E -.->|JWKS| KC[Keycloak]
  B -.->|sign-in| KC
  V[(Vault)] -.->|External Secrets Operator| pod
  V -.-> FE
```

| Port | Default | Serves |
|---|---|---|
| Envoy | 8443 (Helm, mTLS) / 8080 (local) | Public address of the back-end. gRPC-Web to the gRPC port, the HTTP API to the HTTP port. Locally it also sends all other paths to the front-end. |
| Envoy ready | 8081 | `/ready`: probe of Envoy |
| HTTP | 8080 | MCP (`/mcp`), alert intake and webhooks, SCIM, browser traces, `/livez` and `/readyz` |
| Management | 9091 | `/metrics` and `/healthz`. Keep it inside the cluster network: scrape it, but do not route it through the Gateway. `MAYDAY_MANAGEMENT_PORT` and `MAYDAY_MANAGEMENT_HOST` change it. |
| gRPC | 9090 | Native gRPC (h2c), reflection, gRPC health. Envoy calls it. |
| Front-end | 8080 | Web interface, `/config.json`, `/healthz` |

| Mode | Storage | Replicas | Use |
|---|---|---|---|
| Memory | RAM only. A restart loses all data. | 1 | Demos and tests |
| PostgreSQL | `MAYDAY_DATABASE_URL` | 1 | Production, up to 1,000 concurrent users |

On start, Flyway applies the schema migrations in `src/main/resources/db/migration` (`V<n>__<name>.sql`) and records them in `flyway_schema_history`. To change the schema, add a new versioned file. Do not edit an applied one.

The first migration runs `create extension if not exists pg_trgm` for the search indexes. The database user must be allowed to create it, or an administrator creates it first. Put the extension in a schema on the `search_path` of Mayday (for example `public`).

Rules for migrations that are safe to roll back:

- Each migration runs in one transaction. When it fails, PostgreSQL rolls it back and the schema stays at the last good version. Fix the file and start again.
- The previous release must work on the new schema, because Flyway lets an older release start on a schema with newer migrations. Add tables, nullable columns and indexes. Remove or rename in a later release, after no running release uses the old name (expand, then contract).
- To roll back, deploy the previous release. Do not undo migrations by hand.
- Put a statement that cannot run in a transaction (for example `create index concurrently`) in a file of its own.

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `PORT` / `MAYDAY_PORT` | 8080 | HTTP port |
| `MAYDAY_HOST` | `0.0.0.0` | Bind address of HTTP and gRPC. The Helm chart sets `127.0.0.1`, so only the Envoy sidecar reaches them. |
| `MAYDAY_MANAGEMENT_HOST` | `0.0.0.0` | Bind address of the management port (probes, metrics) |
| `MAYDAY_GRPC_PORT` | 9090 | Native gRPC port |
| `MAYDAY_PUBLIC_URL` | `http://localhost:<port>` | External URL, for the links that agents and people get |
| `MAYDAY_SECRET_KEY` | development key (single machine only) | Encrypts stored secrets and gives the key of the audit chain. Use 32+ random characters. Keep it stable. Required with `MAYDAY_DATABASE_URL`: without it Mayday does not start, because the development key is public. |
| `MAYDAY_DATABASE_URL` | – | `postgresql://host:5432/db` or a JDBC URL. Not set = memory only. |
| `MAYDAY_DATABASE_USER`, `MAYDAY_DATABASE_PASSWORD`, `MAYDAY_DATABASE_POOL` | –, –, 20 | Database access. `MAYDAY_DATABASE_POOL` is the size of the main connection pool. |
| `MAYDAY_DATABASE_REPORT_POOL` | 3 | Separate connections for report queries (statement timeout 15 s). Connections: pool + report pool. Keep that number below the database `max_connections`. |
| `MAYDAY_DATABASE_REPORT_ACQUIRE_TIMEOUT` | 10s | Longest wait of a report query for a connection of the report pool |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` | – | Issuer of the access tokens (for example a Keycloak realm). Turns sign-in on. |
| `MAYDAY_OIDC_AUDIENCE` | `mayday` | Audience that each access token must name |
| `MAYDAY_WEB_CLIENT_ID` | `mayday-web` | Public client of the web interface (authorization code flow with PKCE). Redirect URI: `<public URL>/signin-callback` |
| `SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_KEYCLOAK_ISSUER_URI`, `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_KEYCLOAK_CLIENT_ID`, `..._CLIENT_SECRET`, `..._PROVIDER=keycloak`, `..._AUTHORIZATION_GRANT_TYPE=urn:ietf:params:oauth:grant-type:token-exchange` | – | Confidential client that exchanges tokens for agent runs. Helm: `oidc.issuer`, `oidc.clientId` and `oidc.clientSecret` set all of them. |
| `MAYDAY_GROUPS_CLAIM` | `groups` | Claim with the groups of the person. Dotted path for nested claims (`realm_access.roles`). Blank = no group sync from sign-in |
| `MAYDAY_GROUPS_AUTO_CREATE` | false | Groups that no team links to create teams |
| `MAYDAY_GROUPS_FILTER` | – | Regular expression; only matching groups create teams (for example `^oncall-`) |
| `MAYDAY_GROUPS_OWNER_SUFFIX` | – | Group `<name><suffix>` is the owner group of the team of group `<name>` (for example `-owners`) |
| `MAYDAY_ADMIN_EMAILS` | – | These users become administrators at first login. The first user is always an administrator. |
| `ANTHROPIC_API_KEY` | – | Fallback for `MAYDAY_LLM_API_KEY` |
| `MAYDAY_DEMO` | false | Sample data when the store is empty. It does not turn on dev login. |
| `MAYDAY_MAX_STREAMS_PER_PRINCIPAL` | 10 | Live event streams of one user or token per instance (one per browser tab, and a second one for a moment when the tab opens another page or renews its access token) |
| `MAYDAY_LIVE_PING_INTERVAL` | 25s | Interval of the `ping` event on each live stream (`25s`, `300ms`; a number without a unit is seconds). Each ping checks the credentials again. Keep it below the stream idle timeout of Envoy (75 s) and of your load balancer. |
| `MAYDAY_AGENT_CONCURRENCY` | 16 | Parallel built-in agent runs per instance |
| `MAYDAY_AGENTS_REAP_INTERVAL` / `MAYDAY_AGENTS_STALE_AFTER` | 5m / 30m | Every 5 minutes, agent runs that reported nothing for 30 minutes are marked as failed |
| `MAYDAY_ESCALATION_TICK_INTERVAL` | 15s | Interval of the check that pages the next escalation level |
| `MAYDAY_SLACK_BOT_TOKEN`, `MAYDAY_SLACK_SIGNING_SECRET` | – | Slack app: pages as direct messages, and buttons and commands with the signing secret. See [slack.md](slack.md) |
| `MAYDAY_MSTEAMS_APP_ID`, `MAYDAY_MSTEAMS_TENANT_ID`, `MAYDAY_MSTEAMS_CLIENT_SECRET` | – | Microsoft Teams bot: pages in the personal chat, with buttons and commands. Set all three. See [msteams.md](msteams.md) |
| `MAYDAY_PAGING_WEBHOOK_URL` | – | Escalation pages as signed JSON to a chat bridge, SMS gateway or push service. Empty, and no Slack and no Teams: pages show only in Mayday and on the event stream. See [api.md](api.md#page-webhook) |
| `MAYDAY_PAGING_WEBHOOK_SECRET`, `MAYDAY_PAGING_WEBHOOK_HEADERS` | – | HMAC secret of `X-Mayday-Signature`; extra headers `name=value,name2=value2` |

### Teams from your identity provider

There are two ways, and you can use both. A person gets the groups at sign-in, or a SCIM client keeps users and groups up to date.

1. Groups claim: send the groups of the person in the claim that `MAYDAY_GROUPS_CLAIM` names (default `groups`).
2. SCIM 2.0: point the SCIM app of your provider at `<public URL>/scim/v2`. The bearer token is an access token of an administrator with the scope `mayday.scim`. Your identity provider issues it. Mayday issues no tokens, so replace the token before it expires.
3. Link the groups to teams in Mayday, or set `MAYDAY_GROUPS_AUTO_CREATE=true` with a filter such as `^oncall-`.

Microsoft Entra ID: add the groups claim and the optional claims `email` and `xms_edov` to the token configuration. Mayday links an account from SCIM to its first sign-in only when the email is verified, and Entra ID says so with `xms_edov`. In the provisioning, map `userPrincipalName` to `userName`.

### Built-in agent (LLM provider)

A set variable overrides the value in Settings → Agents → LLM provider. The interface shows it read-only with the hint "Set by the environment". An empty variable leaves the value to the interface.

| Variable | Meaning |
|---|---|
| `MAYDAY_LLM_PROVIDER` | `anthropic` or `openai` (OpenAI-compatible API) |
| `MAYDAY_LLM_BASE_URL` | Provider or AI gateway URL, for example `https://ai-gateway.example.com/v1` |
| `MAYDAY_LLM_MODEL` | Model name |
| `MAYDAY_LLM_EFFORT` | `low`, `medium`, `high`, `xhigh` or `max` |
| `MAYDAY_LLM_ENABLED` | `true` or `false` |
| `MAYDAY_LLM_AUTH_STYLE` | `api_key` (header `x-api-key`) or `bearer` (`Authorization: Bearer`). The default follows the provider. |
| `MAYDAY_LLM_CREDENTIAL` | `none`, `static`, `oauth2` or `file` |
| `MAYDAY_LLM_API_KEY` | API key for `static`. Fallback: `ANTHROPIC_API_KEY`. |
| `MAYDAY_LLM_ISSUER` or `MAYDAY_LLM_TOKEN_URL` | `oauth2`: the issuer (Mayday reads the token endpoint from its metadata) or the token endpoint |
| `MAYDAY_LLM_GRANT` | `oauth2`: `client_credentials` (default) or `token_exchange` |
| `MAYDAY_LLM_CLIENT_ID`, `MAYDAY_LLM_CLIENT_SECRET`, `MAYDAY_LLM_CLIENT_AUTH` | `oauth2`: client, secret, and `basic` (default) or `post` for the secret |
| `MAYDAY_LLM_ASSERTION_FILE` | `oauth2`: workload identity token file (client assertion, or subject token for `token_exchange`) |
| `MAYDAY_LLM_SCOPE`, `MAYDAY_LLM_TOKEN_PARAMS` | `oauth2`: scope, and extra token request fields such as `audience=...,resource=...` |
| `MAYDAY_LLM_TOKEN_FILE` | Token for `file`. Another process writes and refreshes it. |
| `MAYDAY_LLM_HEADERS` | Custom headers on each gateway call: `name=value,name2=value2`, for example `x-company-agent-id=mayday-prod` |
| `MAYDAY_LLM_FAKE` | Local runs and tests only. `reply` (one fixed answer) or `budget-exhausted` (every call refused as HTTP 429) replaces the LLM provider; no network call, no credential. Default empty (off). The `local` profile sets `reply`. |
| `MAYDAY_LLM_FAKE_REPLY`, `MAYDAY_LLM_FAKE_LATENCY` | Text and delay of the fake answer. Defaults: a fixed note, `0ms` (`local` profile: `800ms`). |

Mayday uses standard OAuth 2.0 only and works with any compliant authorization server. Details: [Enterprise AI gateway](#enterprise-ai-gateway).

### Audit stream

Every authorization decision, token event, policy change and agent action, for your SIEM.

| Variable | Default | Meaning |
|---|---|---|
| `MAYDAY_AUDIT_SINKS` | `stdout` | Comma separated: `stdout`, `file`, `http`, `loki`, `sentinel`, or `none` |
| `MAYDAY_AUDIT_READS` | true | Record allowed reads. Refusals are always recorded. |
| `MAYDAY_AUDIT_KEY` | derived from `MAYDAY_SECRET_KEY` | HMAC key of the hash chain. Give it to auditors for `audit-verify`. |
| `MAYDAY_AUDIT_INSTANCE` | host name | Name of the audit chain. Mayday adds a boot id, so each start begins a new chain. |
| `MAYDAY_AUDIT_CAPACITY` | 65536 | Records that wait for the writer. When full, new records are dropped and reported as `audit.dropped`. |
| `MAYDAY_AUDIT_FILE` | – | `file`: path of the JSON lines file |
| `MAYDAY_AUDIT_HTTP_URL`, `MAYDAY_AUDIT_HTTP_HEADERS`, `MAYDAY_AUDIT_HTTP_FORMAT` | –, –, `json` | `http`: collector URL, headers (`name=value,...`), `json` or `ndjson` |
| `MAYDAY_AUDIT_LOKI_URL`, `MAYDAY_AUDIT_LOKI_TENANT` | – | `loki`: base URL (or full push URL) and `X-Scope-OrgID` |
| `MAYDAY_AUDIT_LOKI_USER`, `MAYDAY_AUDIT_LOKI_PASSWORD`, `MAYDAY_AUDIT_LOKI_TOKEN`, `MAYDAY_AUDIT_LOKI_LABELS` | – | `loki`: basic auth or bearer token, extra labels (`env=prod,...`) |
| `MAYDAY_AUDIT_SENTINEL_ENDPOINT`, `MAYDAY_AUDIT_SENTINEL_DCR_ID`, `MAYDAY_AUDIT_SENTINEL_STREAM` | –, –, `Custom-MaydayAudit_CL` | `sentinel`: data collection endpoint, rule immutable id, stream |
| `MAYDAY_AUDIT_SENTINEL_TENANT_ID`, `MAYDAY_AUDIT_SENTINEL_CLIENT_ID` | – | `sentinel`: Microsoft Entra tenant and application |
| `MAYDAY_AUDIT_SENTINEL_CLIENT_SECRET` or `MAYDAY_AUDIT_SENTINEL_ASSERTION_FILE` | –, `AZURE_FEDERATED_TOKEN_FILE` | `sentinel`: client secret, or the workload identity token file |

Helm: `audit.*` in `values.yaml` (secrets go to the chart secret). Terraform: `audit_*` variables.

For Microsoft Sentinel, create the custom table `MaydayAudit_CL` and a data collection rule with the stream `Custom-MaydayAudit_CL`. Give the Mayday identity the role *Monitoring Metrics Publisher* on the rule. Columns:

| Type | Columns |
|---|---|
| datetime | `TimeGenerated`, `time` |
| long | `seq` |
| string | `schema`, `id`, `instance`, `category`, `action`, `outcome`, `reason`, `role`, `runId`, `credential`, `traceId`, `prev`, `hash` |
| dynamic | `actor`, `onBehalfOf`, `target`, `source`, `details`, `scopes`, `teams` |

Verify an export (exit code 0 = intact):

```bash
MAYDAY_AUDIT_KEY=... java -jar mayday.jar audit-verify audit.jsonl
```

### Token proxy and tracing

| Variable | Meaning |
|---|---|
| `MAYDAY_PROXY_UPSTREAM` | Token proxy only: the AI gateway URL |
| `MAYDAY_PROXY_LISTEN` | Token proxy only: listen address, for example `127.0.0.1:8091` |
| `MAYDAY_OTEL_ENDPOINT` | OTLP/HTTP endpoint, for example `http://otel-collector:4318`. Empty: tracing is off. |
| `MAYDAY_OTEL_SAMPLING` | Ratio of traces to keep, `0.0` to `1.0` |
| `MAYDAY_OTEL_CAPTURE_CONTENT` | `true` exports prompts, responses and tool arguments. They can contain incident data. Default `false`. |
| `MAYDAY_OTEL_BROWSER` | `true` relays spans of the web interface to `MAYDAY_OTEL_ENDPOINT`. Default `false`. |
| `MAYDAY_METRICS_HISTOGRAMS` | `true` adds histogram buckets to `http_server_requests_seconds` and `grpc_server` for p95 and p99. Default `false`. |
| `MAYDAY_TRACE_URL_TEMPLATE` | Link from a run to its trace, for example `https://grafana.example.com/explore?traceId={traceId}`. Without it, the interface shows the trace ID for copying. |

Spring Boot reads all other `spring.*` and `server.*` properties from the environment too, for example `spring.grpc.server.ssl.*` (as `SPRING_GRPC_SERVER_SSL_*`) for TLS on the gRPC port, or `spring.datasource.hikari.*` and `spring.datasource.reports.hikari.*` (as `SPRING_DATASOURCE_HIKARI_*` and `SPRING_DATASOURCE_REPORTS_HIKARI_*`) for the database pools. The defaults are in `src/main/resources/application.yaml`. Each `mayday.*` setting there has the environment variable of the same name: `MAYDAY_DATABASE_POOL` sets `mayday.database.pool`.

Native gRPC connections have limits: a keepalive ping after 60 s without data (`spring.grpc.server.keepalive.time`), at most 30 minutes per connection (`spring.grpc.server.keepalive.connection.max-age`), 10 minutes idle (`spring.grpc.server.keepalive.connection.max-idle-time`) and 100 concurrent calls per connection. To change them, set the `SPRING_GRPC_SERVER_KEEPALIVE_*` variables.

## Probes and metrics

| Path | Use |
|---|---|
| `/livez` (8080 and 9091) | Liveness probe |
| `/readyz` (8080 and 9091) | Readiness probe. The container health check uses it. |
| `/healthz` (9091) | Overall health |
| `/metrics` (9091) | Prometheus text format. The metrics show audit drops and pool use, so they stay off the public port. |
| `grpc.health.v1.Health/Check` (port 9090) | gRPC health for gRPC load balancers |

Important metrics: `http_server_requests_seconds` (HTTP; tag `uri` is the route), `grpc_server_*` (gRPC calls, also the gRPC-Web calls of browsers), `mayday_live_connections` (open event streams), `mayday_audit_accepted`, `mayday_audit_dropped`, `mayday_audit_sink_delivered`, `_failures`, `_dropped`, `_pending` (tag `sink`), `hikaricp_connections_*` (database pools, tag `pool` is `mayday` or `mayday-reports`; `hikaricp_connections_pending` counts callers that wait), `hikaricp_connections_usage_seconds` (time each caller holds a connection), `jvm_*`. Alert when an audit `dropped` metric is above 0.

## On your machine

With Java 21+, Node.js 22+ and Docker for the gateway and Keycloak (`make build` runs `npm run build` in `web/` and `./gradlew bootJar`; Mayday listens on 8082 behind the gateway):

```bash
make demo
```

With Docker only:

```bash
make up
```

Both open http://localhost:8080 with sample data. Sign in as `admin` with the password `admin-password`. All users: [demo.md](demo.md#users).

The local database keeps its data between runs. When Flyway reports a changed or missing migration (for example after the first migration changed before a release), remove the demo data and start again:

```bash
docker compose down -v
```

`docker compose` also starts a monitoring stack in one `grafana/otel-lgtm` container: Grafana on http://localhost:3000 with Tempo (traces), Prometheus (metrics), Loki (logs) and an OpenTelemetry Collector (OTLP on ports 4317 and 4318). The dashboard "Mayday performance" and the alert rules are provisioned, and Grafana sends its alerts to Mayday. A run in the interface links to its trace in Grafana. See [observability.md](observability.md#local-monitoring-stack).

Local settings are in the Spring profile `local` (`src/main/resources/application-local.yaml`). To run Mayday from an IDE on the same PostgreSQL, gateway and stack, run `make stack`, then start `mayday.MaydayApplicationKt` with `SPRING_PROFILES_ACTIVE=local` and the variables of `local/local.env` (or `make local`). `make` creates `local/local.env` once per machine with the credentials of the local stack and a random secret key; git ignores it. Configuration files hold no credentials: a deployment gives them as environment variables from its secret store. Do not use this profile in production: it turns on demo data, dev sign-in and the fake LLM.

Compose also starts the demo application [Acme Shop](../acme-shop/README.md) from `acme-shop/compose.yaml`. It is a separate app with its own image; production never deploys it.

`deploy/` holds only what production uses: the Helm chart, the Terraform module and `deploy/grafana/` (Mayday's dashboard, alert rules and contact point). The configs of the local stack are in `local/observability/` and `local/envoy/`.

## Container

```bash
docker build -t mayday .
```

```bash
docker build --target frontend -t mayday-frontend .
```

```bash
make keycloak
```

This container has no database, so a restart loses all data. Set `MAYDAY_DATABASE_URL` to keep it.

```bash
docker run -p 8082:8080 -p 9090:9090 --env-file local/local.env -e MAYDAY_PUBLIC_URL=http://localhost:8080 -e SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=http://localhost:8081/realms/mayday -e SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI=http://host.docker.internal:8081/realms/mayday/protocol/openid-connect/certs --add-host=host.docker.internal:host-gateway mayday
```

```bash
make gateway
```

`make gateway` starts the front-end container and Envoy of `compose.yaml`. Open http://localhost:8080 and sign in with a Keycloak user of the local realm.

The front-end image reads `MAYDAY_OIDC_ISSUER` (required), `MAYDAY_WEB_CLIENT_ID` (default `mayday-web`) and `MAYDAY_WEB_SCOPE`. It runs nginx as user 101 on port 8080 and has a health check on `/healthz`.

The image runs `java -XX:+UseZGC -XX:MaxRAMPercentage=75 -jar /opt/mayday/mayday.jar` as user 10001. It exposes ports 8080 and 9090 and has a health check on `/readyz`. The web interface is in the front-end image only.

## Kubernetes (Helm)

```bash
helm install mayday deploy/helm/mayday --set secretKey=$(openssl rand -hex 32) --set publicUrl=https://mayday.example.com --set oidc.issuer=https://sso.example.com/realms/acme --set oidc.audience=mayday --set oidc.webClientId=mayday-web --set database.url=postgresql://db:5432/mayday --set database.user=mayday --set database.password=... --set route.enabled=true --set route.host=mayday.example.com --set 'route.parentRefs[0].name=shared-gateway' --set 'route.parentRefs[0].namespace=gateway-system'
```

The chart needs Kubernetes 1.30 or later (native sidecars, `preStop.sleep`) and the Gateway API with `BackendTLSPolicy` (v1).

- The chart runs one Mayday replica, for up to 1,000 concurrent users. The number is fixed, because Mayday does not share live events between replicas yet ([architecture.md](architecture.md#scale)). The chart needs `database.url`: without a database, a restart loses all data, so Helm refuses the installation.
- Each Mayday pod has Envoy as a native sidecar (`envoy.*`). Envoy listens on 8443 and asks for a client certificate signed by `ca.crt`. It checks the Keycloak token (issuer `oidc.issuer`, audience `oidc.audience`, keys `oidc.jwksUri` or the issuer's default JWKS URI) and applies RBAC. Unknown paths get 404. The configuration is `files/envoy.yaml`; a change restarts the pods. `envoy.trustedProxyHops` is the number of proxies in front of Envoy (default 1, the Gateway). `envoy.maxConnections` is the limit of open client connections per pod (default 50,000), and also of open requests from Envoy to Mayday. Each open browser tab holds one request, its live stream. Above the limit, Envoy refuses new connections and answers HTTP 503 to more requests.
- Mayday binds HTTP and gRPC to 127.0.0.1 (`MAYDAY_HOST`). Only the management port (9091) is open to the cluster network, for the probes (`/healthz/readiness`, `/healthz/liveness`) and Prometheus.
- The service has one port `https` (443, `appProtocol: https`) to Envoy.
- The Envoy certificate: a Secret with `tls.crt` and `tls.key` for `<release>-mayday.<namespace>.svc`, and `ca.crt`, the CA of the client certificate of the Gateway. Name: `envoy.tls.secretName` (default `<release>-mayday-envoy-tls`). Get it from cert-manager or from the vault (`vault.envoyTlsKey`).
- The front-end (`frontend.*`) is a Deployment with its own Service and PodDisruptionBudget (2 replicas by default).
- The route (`route.*`) is a Gateway API HTTPRoute on the Gateway of the cluster, on one host. It sends `/mayday.v1.<Service>` (one prefix for each service in `route.grpcServices`), `/api`, `/scim`, `/telemetry` and `/mcp` to Envoy, and all other paths to the front-end. A BackendTLSPolicy tells the Gateway to verify Envoy with the CA in the ConfigMap `route.envoyCaConfigMap` (default `<release>-mayday-envoy-ca`, for example from trust-manager). The platform team sets the client certificate of the Gateway (`spec.tls.backend.clientCertificateRef`). The platform team must also check the limits from the Gateway to one backend: a Gateway that uses Envoy can allow only 1,024 connections and open requests by default, which is about 1,000 open tabs. Raise them to `envoy.maxConnections` (Envoy Gateway: `maxConnections`, `maxPendingRequests` and `maxParallelRequests` of `circuitBreaker` in a BackendTrafficPolicy).
- Secrets from a vault (`vault.*`): with `vault.enabled=true`, the chart makes ExternalSecrets (External Secrets Operator, `external-secrets.io/v1`) from the store `vault.secretStoreRef`. `vault.secretsKey` holds the keys of `templates/secret.yaml`, `vault.configKey` holds settings as environment variables (`MAYDAY_*`, `SPRING_*`) for Mayday and the front-end, and `vault.envoyTlsKey` holds the Envoy certificate. Envoy needs `oidc.issuer`, `oidc.audience` and `oidc.jwksUri` when Helm renders, so they stay Helm values. `database.url` also stays a Helm value, because Helm cannot see a URL in the vault; the password can come from `vault.secretsKey` (`databasePassword`). Without a vault, use `existingSecret` or `secretKey`.
- Mayday, Envoy and front-end pods wait 5 seconds in `preStop`, so the endpoint removal reaches the Gateway before the process stops.
- `llm.*` sets the `MAYDAY_LLM_*` variables. `llm.apiKeySecret` and `llm.clientSecretSecret` refer to existing secrets.
- `workloadIdentity.*`, `serviceAccount.*`, `podLabels`, `podAnnotations`, `tokenProxy.*`, `otel.*` and `traceUrlTemplate`: see [Enterprise AI gateway](#enterprise-ai-gateway).

## Terraform

`deploy/terraform` installs the chart on any Kubernetes cluster, creates the namespace, a random secret key and the secrets. `route_host` adds the HTTPRoute on the Gateway `gateway_name` in `gateway_namespace` (listener `gateway_section`). `envoy_tls_secret` and `envoy_ca_config_map` name the Envoy certificate and its CA. `frontend_image_repository` is the front-end image; it has the tag `image_tag`.

```bash
cd deploy/terraform && terraform init && terraform apply -var-file=example.tfvars
```

Use your cloud's managed PostgreSQL (RDS, Cloud SQL, Azure Database) and pass its URL in `database_url`.

The `llm_*`, `workload_identity_audience`, `service_account_annotations`, `pod_labels`, `token_proxy_upstream`, `otel_*` and `trace_url_template` variables set the matching chart values. Terraform keeps `llm_api_key` and `llm_client_secret` in the `mayday` secret. `example.tfvars` has an example.

## Enterprise AI gateway

Many organizations send all LLM traffic through an AI gateway (an API gateway or an internal proxy). The gateway identifies the caller, checks its budget and keeps an audit log. Tools come from a tools gateway in the same cloud. Mayday supports this setup:

- OpenAI-compatible or Anthropic API at a custom `MAYDAY_LLM_BASE_URL`.
- Short-lived tokens from any OAuth 2.0 authorization server: client credentials with a secret or a workload identity token, token exchange, or a token file. Mayday finds the token endpoint from the issuer, caches the token and gets a new one before it expires.
- Custom headers on each LLM call, for example an agent registry id. MCP servers with "Use agent identity" get the same token and headers.
- W3C trace context on each call. With `MAYDAY_OTEL_ENDPOINT`, each run has a trace that the gateway can join.

```mermaid
flowchart LR
  M[Mayday pod] -- "Bearer token + custom headers + traceparent" --> G[AI gateway]
  M -- "Bearer token + custom headers" --> T[Tools gateway, MCP]
  M -- "workload identity token" --> E[OAuth 2.0 authorization server]
  E -- "access token" --> M
  G --> L[LLM]
```

### Kubernetes workload identity

1. In your identity provider, trust the cluster's OIDC issuer and allow the service account `system:serviceaccount:<namespace>:<service account>` to get tokens for the gateway.
2. Install the chart:

```yaml
workloadIdentity:
  enabled: true
  audience: https://idp.example.com   # the audience your identity provider expects
llm:
  provider: openai
  baseUrl: https://ai-gateway.example.com/v1
  model: gpt-gateway
  enabled: true
  issuer: https://idp.example.com
  clientId: mayday
  scope: ai-gateway.invoke
  headers:
    x-company-agent-id: mayday-prod   # only if your gateway needs it
```

The chart projects a service account token with that audience to `/var/run/secrets/mayday/workload-identity/token`. With `workloadIdentity.enabled`, `llm.credential` is `oauth2` and `llm.assertionFile` is that path by default.

- Identity provider that exchanges the platform token (RFC 8693): set `llm.grant: token_exchange` and, if needed, `llm.tokenParams: { audience: ... }`.
- Cloud whose webhook writes the token file: set `serviceAccount.create`, `serviceAccount.annotations` and `podLabels` as the webhook needs, leave `workloadIdentity.enabled` off, and set `llm.credential: oauth2` and `llm.assertionFile` to the file the webhook writes.

### Token proxy sidecar

Use the sidecar when a central team owns the gateway credentials, or when other tools in the pod use the same gateway. Set `tokenProxy.enabled=true` and `tokenProxy.upstream`. The chart then:

- Starts a second container from the same image with the argument `token-proxy`, `MAYDAY_PROXY_UPSTREAM` and `MAYDAY_PROXY_LISTEN=127.0.0.1:<tokenProxy.port>`.
- Gives the `llm.*` credential and identity settings to the sidecar, not to Mayday.
- Sets `MAYDAY_LLM_BASE_URL=http://127.0.0.1:<port>` and `MAYDAY_LLM_CREDENTIAL=none` for Mayday.

The sidecar adds the token and the custom headers to each request. MCP servers with "Use agent identity" get no token from Mayday in this mode. Send them through the sidecar too, or give them a static credential.

### Budget used up (HTTP 429)

- Mayday does not retry a call that got HTTP 429.
- The run fails with a clear message. The internal agent pauses for the cooldown that the response states (`Retry-After`, `retry-after-ms`, RateLimit headers, provider reset headers or a `retry_after` JSON field). Without one, it pauses for 15 minutes. The LLM settings page shows the pause in yellow.
- A 429 from an MCP server pauses only that server, with the same cooldown rules.
- Manual runs of the built-in agent fail with `UNAVAILABLE` while the agent is paused. External agents continue to work.
- Saving the LLM settings ends the pause.
- Alert intake and incidents never wait for an agent. A paused agent does not change them.

## Run without an agent

Mayday works fully without an LLM provider and without external agents:

- Incidents, alerts, timelines, postmortems, runbooks, reports and policies work as usual. People write the content.
- The agent buttons on an incident or alert open a dialog that tells you how to configure an agent. Nothing fails.
- Settings → Agents shows that the built-in agent needs an LLM provider.
- Do not set `MAYDAY_LLM_*`. Leave `MAYDAY_OTEL_ENDPOINT` empty if you do not collect traces.

You can add an LLM provider or an external agent at any time. A restart is not necessary.

## Bare metal

Run `java -XX:+UseZGC -jar mayday.jar` with systemd, set the variables in an environment file, and run the gateway (Envoy with `local/envoy/envoy.yaml`, upstream addresses changed to the Mayday host), and put a TLS reverse proxy in front of the gateway. Turn off response buffering for gRPC-Web (`/mayday.v1.*`), because `EventService.Subscribe` is a long stream. For native gRPC, the proxy must forward HTTP/2 to port 9090 (h2c).

## Sizing

Measured: one user (a browser tab with its live stream and about 4 connections) costs about 65 KiB of live heap (class histogram after a full GC); 1,000 users fit one replica of 2 CPU and 2 GiB (`load/README.md`). For more load, give the replica more CPU. Watch `http_server_requests_seconds`, `grpc_server_*` and `mayday_live_connections` on `/metrics`.

## Back up and restore

Use your normal PostgreSQL backups.
