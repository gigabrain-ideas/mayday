# Observability

Mayday sends OpenTelemetry traces. Operators use them to see what an agent did during an incident: each LLM call, each tool call and each change that the tool made. Requests, alert intake and webhooks are traced too. The web interface can send its own spans, so one trace goes from the click in the browser to the database.

Metrics stay on Prometheus at `/metrics` on the management port 9091 (see [deployment.md](deployment.md)).

For development and load tests, `make up` starts a full monitoring stack next to Mayday: see [Local monitoring stack](#local-monitoring-stack).

## Design

- The domain uses the `Telemetry` port (`mayday.shared.domain.secondary.Telemetry`). It has no OpenTelemetry types.
- `shared/infrastructure/telemetry/OtelTelemetry` implements the port with the OpenTelemetry API. The span is current in the coroutine context (`asContextElement()`), so it stays the parent across `delay`, `withContext` and dispatcher changes.
- `shared/infrastructure/telemetry/TelemetryConfiguration` adds Mayday settings to Spring Boot's OpenTelemetry auto-configuration (`spring-boot-starter-opentelemetry`): sampler, resource attributes, `MAYDAY_OTEL_ENDPOINT`, and the global SDK instance.
- `TelemetryConfiguration` declares the `Telemetry` bean. Spring injects it into the services, the webhook dispatcher, the credentials and the LLM adapters.
- Spring observations make the server spans for HTTP and gRPC (also the gRPC-Web calls of browsers, which arrive as gRPC through the gateway). Spring Security makes no spans (`management.observations.enable.spring.security=false`). Domain spans of a request are children of its server span.
- Spring context propagation (`spring.reactor.context-propagation: auto`) gives each suspend handler the HTTP server span and the `AuditContext` of its request (`AuditContextAccessor`). Without it, a suspend handler that resumes on another thread (after a PostgreSQL call on the IO dispatcher) loses the span, and its domain spans start new traces.
- One action is one trace. Work that outlives the request (agent triggers, agent runs, webhook dispatch) is launched with `Telemetry.propagate()` and continues the trace as child spans. Each domain event carries the `traceparent` of the span that published it (`TracedEventBus`), and the browser continues that trace for the reloads that the event causes.
- A failed block sets the span status to ERROR, records the exception and sets `error.type` (the domain error code, for example `forbidden`, or the exception class). A cancelled coroutine is not an error: the span gets `mayday.cancelled=true`.
- Span names have low cardinality. Ids are attributes, not names. Agent names and tool names come from configuration and are few.
- The gateway forwards the `traceparent` header of the browser, so a gRPC server span continues the browser trace.
- Probes, metric scrapes and the browser relay (`/metrics`, `/healthz`, `/livez`, `/readyz`, `/telemetry/`) make no server spans and no `http_server_requests` samples. They run every few seconds and tell nothing about the requests of users.

## Spans

| Span name | Kind | Key attributes | Parent |
|---|---|---|---|
| HTTP `POST /api/v1/alerts` and others | SERVER | `http.*` (Spring) | caller or root |
| `mayday.v1.<Service>/<Method>` | SERVER | `rpc.*` (Spring gRPC) | caller or root |
| `alert.ingest` | INTERNAL | `mayday.alert.source`, `.severity`, `.status`, `.outcome` (`created`, `deduplicated`, `reopened`, `resolved`), `.id`, `.team_id`, `.count`, `mayday.incident.key` | request span |
| `incident.declare` | INTERNAL | `mayday.incident.trigger` (`manual`, `alert`), `.severity`, `.id`, `.key`, `mayday.actor.kind` | request, `alert.ingest` or `execute_tool` |
| `incident.update` | INTERNAL | `mayday.incident.id`, `.key`, `.status.from`, `.status.to`, `.severity`, `mayday.actor.kind`; events `incident.resolved`, `incident.reopened` | request or `execute_tool` |
| `agent.alert_triggers` | INTERNAL | `mayday.alert.id` | `alert.ingest` (background) |
| `invoke_agent <agent>` | INTERNAL | `gen_ai.operation.name=invoke_agent`, `gen_ai.agent.id`, `gen_ai.agent.name`, `gen_ai.conversation.id` (run id), `gen_ai.provider.name`, `gen_ai.request.model`, `mayday.run.*` | the span that started the run: `agent.alert_triggers`, the request, or `tools/call` (background run) |
| `chat` | CLIENT | `gen_ai.operation.name=chat`, `gen_ai.response.model`, `gen_ai.response.finish_reasons`, `gen_ai.usage.input_tokens`, `gen_ai.usage.output_tokens`, `gen_ai.provider.name`, `gen_ai.request.model`, `mayday.agent.tools` | `invoke_agent` |
| `execute_tool <tool>` | INTERNAL | `gen_ai.operation.name=execute_tool`, `gen_ai.tool.name`, `gen_ai.tool.call.id`, `mayday.tool.error` | `invoke_agent` |
| `agent.dispatch <agent>` | PRODUCER | `gen_ai.agent.*`, `mayday.run.*` | the span that started the run (background run) |
| `POST webhook` | CLIENT | `http.request.method`, `server.address`, `server.port`, `http.response.status_code`, `http.request.resend_count`, `mayday.agent.id`, `mayday.run.id` | `agent.dispatch` |
| `page.load <route>`, `click`, `submit` (service `mayday-web`) | INTERNAL | `page.route`, `mayday.incident.key` or `mayday.alert.id` (incident and alert pages), `ui.element`, `ui.label`, `browser.*_ms` | root (browser) |
| `page.view <route>` (service `mayday-web`) | INTERNAL | `page.route`, `page.from`, `mayday.incident.key` or `mayday.alert.id` | the `click` or `submit` that opened the page, else root |
| `live <event type>` (service `mayday-web`) | CONSUMER | `mayday.event.type`, `messaging.system=mayday-live`, `page.route` | the server span that published the event |
| `<Service>/<Method>`, `browser.error` (service `mayday-web`) | CLIENT, INTERNAL | `rpc.service`, `rpc.method`, `rpc.grpc.status_code`, `http.response.status_code`, `page.route`, `error.type`; event `exception` | the open browser span, else root; the server span is a child of the CLIENT span |
| `tools/call <tool>`; `initialize`, `tools/list`, `ping` and the other MCP methods by name | INTERNAL | `mcp.method.name`, `gen_ai.operation.name=execute_tool` and `gen_ai.tool.name` (tool calls), `jsonrpc.request.id`, `mayday.actor.kind`, `mayday.actor.delegated`, `mayday.run.id`, `error.type` (JSON-RPC error code or domain code) | HTTP `POST /mcp`, or the caller span in `params._meta.traceparent` (link to `POST /mcp`) |

The built-in agent calls the Mayday tools directly. `execute_tool` is the only tool span for these calls; the tools have no span of their own. External agents call the same tools through MCP; `tools/call` is the tool span for them.

### GenAI and MCP conventions

Mayday uses the OpenTelemetry semantic conventions for generative AI (`gen_ai.*`, operations `invoke_agent`, `chat`, `execute_tool`) and for MCP (`mcp.method.name`, `jsonrpc.request.id`). Mayday-specific attributes start with `mayday.`.

### Content capture and privacy

Prompts, model answers and tool arguments are not exported by default. Set `MAYDAY_OTEL_CAPTURE_CONTENT=true` to add them: `gen_ai.choice` events on `chat`, `gen_ai.tool.call.arguments` on `execute_tool` and `tools/call` (each value is cut at 8000 characters). This content can contain incident data and personal data. Turn it on only when the trace backend has the same access control as Mayday.

Mayday never puts tokens, secrets, API keys or e-mail addresses in attributes. Users and agents appear as ids and actor kinds.

## One trace per action

A trace starts where the action starts: a click or page load in the browser, an alert webhook, an MCP call, an API call. Everything that the action causes is in the same trace, also work that runs later in the background:

```mermaid
flowchart TD
  WH["POST /api/v1/integrations/alertmanager<br/>SERVER (Grafana)"] --> AI["alert.ingest"]
  AI --> ID["incident.declare"]
  AI --> AT["agent.alert_triggers<br/>(background)"]
  AT --> RUN["invoke_agent Mayday agent<br/>AgentRun.traceId"]
  RUN --> CH["chat"] & TO["execute_tool update_incident"] --> IU["incident.update"]
  AI -. "event alert.created<br/>traceparent" .-> LIVE["live alert.created<br/>CONSUMER, mayday-web (each open tab)"]
  LIVE --> RPC["AlertService/ListAlerts<br/>CLIENT, mayday-web"] --> SRV["http post /mayday.v1.AlertService/ListAlerts<br/>SERVER"] --> GRPC["mayday.v1.AlertService/ListAlerts<br/>SERVER (gRPC)"]
```

- A run continues the trace that started it. `AgentRun.traceId` is that trace: the run opens the whole story from the alert or click to the change that the agent made.
- Runs last seconds to minutes, so a trace can be longer than its first request. The request span keeps its own duration; the latency of requests stays correct in metrics and in the span.
- Sampling: when the trigger is sampled, the run is a child. When the trigger is not sampled (`MAYDAY_OTEL_SAMPLING` below 1), the run starts its own trace, is always sampled (`MAYDAY_OTEL_SAMPLE_AGENT_RUNS`), and links to the trigger: the span attribute `mayday.link.traceparent` becomes a span link and is not stored.
- Events: `TracedEventBus` adds the `traceparent` of the current span to each domain event. `EventService.Subscribe` sends it to browsers (`Event.traceparent`).
- A push agent receives the `traceparent` header of `POST webhook`, so the trace of the agent continues the run trace.
- Each open browser tab that reacts to an event adds a `live` span and its reloads to the trace of the event. With many open tabs, keep `MAYDAY_OTEL_BROWSER` off or use tail sampling in the collector.

## Follow an agent run during an incident

1. Open the incident and its agent runs. Each run has a trace id (`AgentRun.traceId`). The value is empty when the run was not sampled or tracing is off.
2. Search for the trace id in the trace backend (Jaeger, Tempo, Honeycomb, Datadog and others).
3. Read the trace: `invoke_agent` → `chat` (one per model turn, with token use) and `execute_tool <tool>` (one per tool call) → domain spans such as `incident.update` with the change that the tool made.
4. Failed tool calls have status ERROR and `mayday.tool.error=true`. A run that failed has `mayday.run.status=FAILED` and the exception.
5. For external agents, search for `mayday.run.id=<run id>` on `tools/call` spans: each MCP call of the agent with the delegated token of the run has it. An MCP client that sends `params._meta.traceparent` (MCP trace context) gets the Mayday spans in its own trace, also when no `traceparent` header reaches Mayday.

```mermaid
flowchart TD
  REQ["HTTP or gRPC request<br/>SERVER"] --> RUN
  RUN["invoke_agent Mayday agent<br/>trace id = AgentRun.traceId"] --> C1["chat (turn 0)<br/>CLIENT, tokens"]
  RUN --> T1["execute_tool update_incident"]
  T1 --> D1["incident.update<br/>status IDENTIFIED"]
  RUN --> C2["chat (turn 1)<br/>CLIENT, final answer"]
  DSP["agent.dispatch Fixer<br/>PRODUCER"] --> WH["POST webhook<br/>CLIENT, traceparent"]
  WH -. traceparent .-> EXT["external agent trace"]
  EXT -. delegated token .-> MCP["tools/call get_incident<br/>mayday.run.id"]
```

## Configuration

Spring Boot reads the standard `OTEL_*` variables too (for example `OTEL_EXPORTER_OTLP_HEADERS`, `OTEL_RESOURCE_ATTRIBUTES`, `OTEL_SERVICE_NAME`, `OTEL_SDK_DISABLED`). They have priority over `application.yaml`.

| Variable | Default | Effect |
|---|---|---|
| `MAYDAY_OTEL_ENDPOINT` | empty | OTLP base URL, for example `http://otel-collector:4318`. Mayday adds `/v1/traces` and `/v1/metrics` for HTTP. It has priority over `OTEL_EXPORTER_OTLP_ENDPOINT`. |
| `OTEL_EXPORTER_OTLP_ENDPOINT`, `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` | empty | Standard alternatives. Without any endpoint Mayday exports no spans and makes no network calls for telemetry. |
| `MAYDAY_OTEL_TRANSPORT` | `http` | `http` (port 4318) or `grpc` (port 4317). |
| `MAYDAY_OTEL_SAMPLING` | `1.0` | Ratio of new traces that are sampled (0.0 to 1.0). Parent-based: a request with a sampled `traceparent` is always sampled. `OTEL_TRACES_SAMPLER_ARG` has priority. |
| `MAYDAY_OTEL_SAMPLE_AGENT_RUNS` | `true` | Sample each agent run root span, also when the ratio drops other traces. |
| `MAYDAY_OTEL_CAPTURE_CONTENT` | `false` | Export prompts, answers and tool arguments. See the privacy note. |
| `MAYDAY_OTEL_METRICS` | `false` | Also push metrics with OTLP. `OTEL_METRICS_EXPORTER=otlp` does the same. Prometheus at `/metrics` stays on. |
| `MAYDAY_ENVIRONMENT` | empty | Resource attribute `deployment.environment`, for example `production`. |
| `MAYDAY_OTEL_BROWSER` | `false` | Relay spans of the web interface to `MAYDAY_OTEL_ENDPOINT`. See [Browser traces](#browser-traces). |
| `MAYDAY_METRICS_HISTOGRAMS` | `false` | Histogram buckets for `http_server_requests_seconds` and `grpc_server`, so PromQL can compute p95 and p99. About 70 more series per route. |

Resource attributes: `service.name=mayday` (from `spring.application.name`), `service.version`, `deployment.environment` when set.

Mayday registers its SDK as `GlobalOpenTelemetry`, so libraries that use the global instance share the exporter and the context.

## Browser traces

The page may connect only to its own origin (CSP `connect-src 'self'`), so it cannot send spans to the collector. With `MAYDAY_OTEL_BROWSER=true` and `MAYDAY_OTEL_ENDPOINT` set, Mayday relays them.

- The web interface (`web/src/lib/telemetry.ts`, no extra libraries) gives a trace for every page. The first page opens `page.load <route>` (with navigation timings). Each later page opens `page.view <route>`. A `click` or `submit` opens a root span too. A page that the click opened in the last 500 ms is its child, so one trace shows the click, the page and its calls. A live event opens a `live <type>` CONSUMER span below the server span that published it. Service name: `mayday-web`.
- Incident and alert pages put `mayday.incident.key` or `mayday.alert.id` on every browser span, the same attribute as the server spans. TraceQL `{ span.mayday.incident.key = "INC-48" }` finds what people and agents did on one incident.
- API calls that start while such a span is open are its CLIENT children. The span closes when its calls and child spans are done and nothing new started for 300 ms (a live span waits at least 3.5 s, because pages spread their reloads over 3 s; any span closes after 15 s).
- Each call sends a W3C `traceparent` header. The server span of the call is a child of the CLIENT span: one trace has the user action, the API calls, the HTTP server spans, the gRPC spans and the domain spans.
- Uncaught errors are `browser.error` spans with the stack trace, children of the open action.
- Labels: `ui.label` is the accessible name of a button (at most 40 characters) or the route of a link. Text that can hold incident data (titles, names) is not recorded.
- Browsers have no async context: the open span is the latest one. A call that another part of the page starts in the short window of an action joins that action.
- Streams of live events (`EventService/Subscribe`) get no span: they stay open for hours.
- The page sends batches as OTLP/JSON to `POST /telemetry/v1/traces` every 5 s, at 200 spans, and when the tab is hidden. It keeps at most 512 spans; when the queue is full it drops the oldest.
- The sign-in page has no session: the relay answers 401, and the page keeps its spans. Before the sign-in redirect it puts them in `sessionStorage`; the first page after sign-in sends them.
- The relay accepts signed-in users only (session cookie with `X-Requested-With: mayday`, or a bearer token), `application/json` or `application/x-protobuf`, at most 256 KiB. It sends the body unchanged to `<endpoint>/v1/traces` and answers 202. Mayday does not read or change the spans.
- The relay is not in the audit stream: it changes no data, and a record for each batch of each user would fill the stream.
- When browser tracing is off, the relay answers 404 and the page stops recording until the next page load.

Positive:

- A user says the incident list is slow. The `click` span on "Incidents" takes 2 s; its `IncidentService/ListIncidents` CLIENT span takes 2 s and the server span below it 40 ms: the delay is in the network or a proxy.
- An alert arrives while an operator has the alert list open. The trace of the webhook shows `alert.ingest`, the `live alert.created` span of the tab and its `ListAlerts` reload, with the server spans of that reload.
- An uncaught error in the alert page shows as `browser.error` with the stack trace and the route `/alerts/:id`.

Negative:

- Before sign-in the relay answers 401; the page drops that batch and tries again with the next one.
- The collector is down: the relay answers 503 and the page drops the batch. Requests of the user are not slower.
- A page on another site posts to the relay with the cookie of the user: 403, because the request has no `X-Requested-With` header.

## Local monitoring stack

`make up` starts Mayday, PostgreSQL and a monitoring stack. Everything runs on the machine of the developer. Use it to explore traces, watch dashboards during load tests and try alert rules. Grafana sends its alerts to Mayday, so an alert rule opens a Mayday alert like in production.

One container, `grafana/otel-lgtm`, holds the monitoring stack (service `lgtm`):

| Component | Port on the host | Job |
|---|---|---|
| Grafana | 3000 | Dashboards, Explore, alert rules. No sign-in (anonymous administrator). |
| OpenTelemetry Collector | 4317 and 4318 (OTLP) | Receives OTLP traces, metrics and logs. |
| Prometheus | – | Metrics, with exemplars. Scrapes `/metrics` of Mayday every 5 s (the container `mayday:9091` and a Mayday on the host, `host.docker.internal:9091`; the target that does not run shows as down). Other local apps join with container labels: `dev.local.metrics.port` (and `dev.local.metrics.path`). |
| Tempo | – | Traces. Makes span metrics and the service graph and writes them to Prometheus. |
| Loki | 3100 (local address only) | OTLP logs and the audit stream. |

The service `postgres-exporter` gives the PostgreSQL statistics (`pg_stat_*`). Port 9090 of Prometheus stays in the container, because native gRPC of Mayday uses it.

The stack's configuration is in `local/observability/` (local only): `prometheus.yaml` (scrapes) and `grafana/` (data sources, dashboard provider). Compose mounts them over the files of the image. Mayday's dashboard, alert rules and contact point are in `deploy/grafana/`; the local Grafana mounts them, and production Grafana uses the same files. Data stays in the Docker volume `lgtm`. `docker compose down -v` deletes it.

```mermaid
flowchart LR
  B["Browser<br/>mayday-web"] -- "OTLP/JSON<br/>/telemetry/v1/traces" --> M["Mayday"]
  subgraph LGTM["lgtm (grafana/otel-lgtm)"]
    C["Collector"] --> T[("Tempo")]
    C --> PR[("Prometheus")]
    C --> L[("Loki")]
    T -- "span metrics, service graph" --> PR
    G["Grafana"] --> T & PR & L
  end
  M -- "OTLP traces" --> C
  PR -- "scrape /metrics (5 s)" --> M
  PR -- "scrape" --> E["postgres-exporter"] -- "pg_stat_*" --> P[("PostgreSQL")]
  M -- "audit stream" --> L
  G -- "alert webhook (Bearer token)" --> M
```

### Signals

| Signal | Source | Where |
|---|---|---|
| Traces | Mayday (`mayday`), web interface (`mayday-web`), any OTLP client on `localhost:4318` | Tempo. A run in Mayday links to its trace in Grafana (`MAYDAY_TRACE_URL_TEMPLATE`). |
| Metrics | `/metrics` of Mayday (job `mayday`), PostgreSQL (job `postgres-exporter`), span metrics (`traces_spanmetrics_*`) and service graph (`traces_service_graph_*`) from Tempo | Prometheus, data source uid `mimir`. Latency histograms are on (`MAYDAY_METRICS_HISTOGRAMS=true`). |
| Logs | Mayday sends its log records over OTLP when `MAYDAY_OTEL_ENDPOINT` is set. Any OTLP client on `localhost:4318`. The stack does not collect container logs: use `docker compose logs`. | Loki, label `service_name`. A record with a trace id links to the trace. |
| Audit | Loki sink of the audit stream | Loki, `service_name="mayday-audit"` |

### Provisioned content

Grafana reads everything from files at start. Change a file and restart the stack (`docker compose restart lgtm`); dashboards reload within 10 s.

- Data sources (`local/observability/grafana/datasources.yaml`): Prometheus (uid `mimir`, default, exemplars link to Tempo), Loki (trace id links to Tempo), Tempo (links to logs and to span metrics, service graph).
- Dashboard **Mayday performance** (`deploy/grafana/dashboards/mayday-performance.json`, also the home page): overview (throughput, errors, p95, live connections, pool use, CPU), requests by route, domain operations from span metrics, browser spans, slow traces, service graph, logs, JVM, database pool, PostgreSQL, audit stream. Save a changed dashboard with **Export → Save to file** into `deploy/grafana/dashboards/`; every JSON file there is loaded.
- Alert rules (`deploy/grafana/alerting/rules.yaml`, folder Mayday):

| Rule | Condition | Severity |
|---|---|---|
| `MaydayDown` | No Mayday instance answers the scrape for 1 min | critical |
| `HighHttpErrorRate` | More than 5% of requests answer 5xx for 2 min | high |
| `SlowHttpRequests` | p95 request duration above 500 ms for 5 min (live event streams not included) | warning |
| `DatabasePoolSaturated` | Requests wait for a database connection for 2 min | warning |
| `JvmHeapHigh` | Heap above 90% for 5 min | warning |
| `AuditRecordsDropped` | Mayday dropped audit records | high |
| `AgentRunsFailing` | An agent run or dispatch failed in the last 10 min | warning |
| `AlertIntakeStorm` | Mayday takes in more than 120 alerts per minute through `/api/v1/alerts` | warning |

- Other apps bring their own content. The demo application [Acme Shop](../acme-shop/README.md) deploys its folder "Acme Shop", its rules and its dashboard through the Grafana API when it starts; its alerts reach Mayday through the same contact point.

- Contact point and policy (`deploy/grafana/alerting/notifications.yaml`): every alert goes to `POST /api/v1/integrations/alertmanager` of Mayday (Grafana sends the Alertmanager webhook format). Each rule must have a `team` label; the rules above use `team: sre`. Grafana also sends the resolve, and Mayday resolves the alert.

### Authentication of the alert webhook

Grafana is an integration. It gets a token from Keycloak with the client credentials grant of the client `alertmanager` (`MAYDAY_ALERT_CLIENT_ID`, `MAYDAY_ALERT_CLIENT_SECRET` in `local/local.env`) and sends it as a bearer token. Acme Shop does the same with the client `acme-shop`.

A client credentials token with only the scope `mayday.alerts` is an integration in Mayday:

- It is a machine identity with the name of its OAuth client. Mayday creates no account for it, and audit records show the actor type `integration`.
- It sends alerts for any team. It cannot read or change other data.
- The identity provider decides which clients are integrations: only clients that have the scope `mayday.alerts` get it. Disable the client in Keycloak to stop the integration.
- A personal API token with only `alerts_ingest` still sends alerts only for the teams of its owner.
- A service account with more scopes (for example SCIM) is no integration and keeps its account.

In production, make one confidential client for each integration in your identity provider: client credentials grant only, the scope `mayday.alerts` only, audience `mayday`, short token lifetime. Use `private_key_jwt` instead of a client secret where the integration supports it.

### Settings

The Mayday settings for local runs are in the Spring profile `local` (`src/main/resources/application-local.yaml`): PostgreSQL, the OTLP endpoint, the Loki audit sink, latency histograms, browser spans, demo data and dev sign-in, the fake LLM and the Grafana trace link. All use `localhost`. The Mayday container of `compose.yaml` turns the profile on (`SPRING_PROFILES_ACTIVE=local`) and sets only the container host names (`postgres`, `keycloak`, `lgtm`). A Mayday on the host (an IDE, `make local`) needs `SPRING_PROFILES_ACTIVE=local` and the credentials of `local/local.env`, which `make` creates; `make stack` starts the stack for it. Each value can still be changed with its environment variable.

| Variable (compose) | Default | Use |
|---|---|---|
| `MAYDAY_ALERT_WEBHOOK_URL` | `http://mayday:8080/api/v1/integrations/alertmanager` | `make stack` sets `http://host.docker.internal:8080/api/v1/integrations/alertmanager`. |
| `MAYDAY_POSTGRES_PORT` | `5432` | Host port of PostgreSQL (127.0.0.1 only). Loki is on 127.0.0.1:3100. |
| `MAYDAY_LLM_FAKE`, `MAYDAY_LLM_FAKE_LATENCY`, `ANTHROPIC_API_KEY`, `MAYDAY_SECRET_KEY` | from the profile | Passed from the shell when set. |

A load generator sends its own spans to `localhost:4318` (OTLP/HTTP) or `localhost:4317` (gRPC). Send a `traceparent` header with each request, and the trace of the load generator contains the Mayday spans.

### Use cases

Positive:

- A developer runs a load test against `localhost:8080`. The dashboard shows throughput by gRPC method, p95 per route and pool use. A dot on the latency graph (an exemplar) opens the trace of a slow request.
- The pool panel shows connections that wait, and `DatabasePoolSaturated` fires. Mayday opens an alert for the SRE team; when the load stops, the alert resolves.
- A developer writes a new alert rule in `rules.yaml` with a `team` label, restarts Grafana and sees the alert in Mayday.
- The `local` profile starts Mayday with the fake LLM (`MAYDAY_LLM_FAKE=reply`, 800 ms per call). A developer clicks Analyze on an incident: one trace shows the click, the run, the `chat` spans and the page reloads, at no LLM cost.
- `MAYDAY_LLM_FAKE=budget-exhausted docker compose up -d mayday`: each run fails as after HTTP 429. The trace keeps the click, the run (`error.type=budget_exhausted`) and the failed `chat` span, and the agent panels show the failure.
- A developer runs `make stack` and starts Mayday in the IDE with `SPRING_PROFILES_ACTIVE=local`. Mayday uses the PostgreSQL of the stack, and its traces, metrics and alerts appear in Grafana as with the container.

Negative:

- A rule has no `team` label: Mayday refuses the alert (`invalid`) and Grafana shows the delivery error in the contact point.
- The secret of the client `alertmanager` is wrong: Keycloak gives no token, and Grafana shows the error in the contact point.
- A client gets the scopes `mayday.alerts` and `mayday.read`: it is no integration, Mayday links it to an account, and it sends alerts only for the teams of that account.
- `MAYDAY_LLM_FAKE=` (empty) and no LLM provider is set: the agent panels and `AgentRunsFailing` stay empty.
- A third app listens on port 9091 of the host: Prometheus scrapes it as job `mayday`.

## Sampling at scale

Most spans come from requests. Agent runs are few (thousands each day) and are always sampled by default.

- Small installations: keep `MAYDAY_OTEL_SAMPLING=1.0`.
- Large installations: set `MAYDAY_OTEL_SAMPLING=0.05` to `0.1`. Keep `MAYDAY_OTEL_SAMPLE_AGENT_RUNS=true`. Alert intake and incident changes from agents stay complete in the run trace.
- Use an OpenTelemetry Collector near Mayday for batching, tail sampling and retries. Mayday sends batches (Spring defaults: queue 2048 spans, batch 512, delay 5 s). When the queue is full, Mayday drops spans and does not block requests.
- An unsampled span costs a few object allocations. Attributes are not recorded on unsampled spans.

## Use cases

Positive:

- An operator opens a failed agent run, copies the trace id and sees that the third tool call returned `forbidden` because the delegating user is a viewer of the team.
- An operator sees that an agent run took 90 s, of which 80 s were in two `chat` spans with 150,000 input tokens.
- An SRE follows an alert from the Alertmanager webhook (`POST /api/v1/integrations/alertmanager`) through `alert.ingest` to the automatic `incident.declare`.
- A push agent continues the trace from the `traceparent` header and its MCP calls back to Mayday carry `mayday.run.id`.

Negative:

- No endpoint is set: Mayday starts, runs and logs no export errors. It records no spans (they would go nowhere and cost CPU and memory on every call), but each request still has a valid trace id: audit records and runs keep it, and calls pass it on. No backend has the trace.
- `MAYDAY_OTEL_SAMPLING=0` and `MAYDAY_OTEL_SAMPLE_AGENT_RUNS=false`: runs have an empty trace id.
- Content capture is off: the trace shows which tools ran and their status, but not the prompts or arguments.
- A request without a `traceparent` header starts its own trace.

## Limitations

- Browser spans: the page reads `grpc-status` only from the response headers (errors without a message body). A gRPC error in the trailer frame of a successful HTTP answer shows as a successful browser span; the server span has the error.
- Log lines have a trace id only when the logging thread has the span in its MDC. Lines from coroutines on other dispatchers can lack it.
- The link from a background run to the request that started it needs the agents context to send `mayday.link.traceparent` with the run span.
