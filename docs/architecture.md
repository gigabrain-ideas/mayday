# Architecture

Mayday is one deployable service. It uses domain-driven design (DDD) for the model and hexagonal architecture (ports and adapters) for the boundaries. You can replace each adapter without a change to the domain.

The C4 diagrams (system context, containers, components, code) are in [c4.md](c4.md).

## Principles

- Each bounded context is a hexagon with the same layout:
  - `domain/model`: entities, value objects, inputs and views.
  - `domain/logic`: the services. Each `@Service` implements the primary port of its context. Small `@Component` helpers keep each service short.
  - `ports/primary`: the interfaces that drive the context (use cases). Adapters and other contexts call only these.
  - `ports/secondary`: the interfaces that the context drives (repositories, providers, callbacks to other contexts).
- Shared code is in `mayday.shared` with the same layout. For example `DomainException`, `Ids` and `Page` are in `shared/domain/model`, `SecretBox` is in `shared/domain/logic`, and `EventPublisher` and `Telemetry` are in `shared/ports/secondary`.
- `mayday.adapters` holds the driving (primary) adapters: gRPC, HTTP edges, MCP server and Mayday tools, SCIM, sign-in, CLI, the scheduled jobs and the demo data.
- `mayday.infrastructure` holds the driven (secondary) adapters: storage, LLM providers, credentials, webhooks, paging, audit sinks, MCP client, token signing and telemetry.
- The domain has no serialization. Each adapter owns its data transfer objects (DTOs) and converts them at the port:
  - `infrastructure/json`: `*Json` DTOs, the wire format of gRPC, MCP tools, HTTP edges, run subjects and claimed runs. `toJson()` maps a domain object to its DTO; input DTOs also have `toDomain()`.
  - `infrastructure/documents`: `*Document` DTOs, the stored JSON of `MemoryStore` and `PostgresStore`. `Documents` holds one `DocumentCodec` per stored type.
  - Adapter-local messages: `AuditRecordLine` (audit line and hash chain), `DomainEventMessage` (Postgres event bus), `PageNoticeMessage` (paging webhook), `WebhookPayload` (push agents).
- A context calls another context only through its primary port, never through its repositories.
- The domain uses Spring stereotypes (`@Service`, `@Component`) and constructor injection only. `@Lazy` on a callback port breaks a cycle between two contexts. A port with more than one adapter has one main bean; the other beans are `@Fallback`.
- Each infrastructure package has its own `@Configuration`. Spring Boot is the composition root. `MaydayApplication.kt` binds the settings and runs the start-up task only.
- Background work uses Spring executors and `@Scheduled` jobs. Built-in agent runs use a thread pool of `MAYDAY_AGENT_CONCURRENCY` threads. Push deliveries and alert triggers use virtual threads.
- Ports and services are `suspend` functions. Blocking work (JDBC, LLM and identity-provider calls) runs on the IO dispatcher.
- The API contract is in `proto/mayday/v1/*.proto`. Scripts and services use it through native gRPC. The web interface uses gRPC-Web through the gateway (Envoy), which turns each call into native gRPC.
- Each port has a contract test suite. Each adapter must pass it (see [testing.md](testing.md)).
- The service is stateless when it uses PostgreSQL. Sessions are signed cookies. Live events use PostgreSQL `LISTEN/NOTIFY`. You can run many replicas.

## Context map

```mermaid
flowchart LR
  subgraph Core
    INC[Incidents]
    ALR[Alerting]
    AGT[Agents]
  end
  subgraph Supporting
    POL[Policy]
    IDN[Identity and access]
    DIR[Directory]
    ONC[On-call]
    ESC[Escalation]
    REP[Reporting]
  end
  TOOLS[Tools: use cases as tools]
  AUD[Audit: stream for the SIEM]

  ALR -- opens incidents, adds timeline entries --> INC
  ALR -- AlertAutomation port --> AGT
  AGT -- writes through --> TOOLS
  TOOLS --> INC
  TOOLS --> ALR
  TOOLS --> POL
  INC -- PolicyReader --> POL
  ALR -- PolicyReader --> POL
  AGT -- PolicyReader --> POL
  IDN -- AgentIdentityLookup --> AGT
  POL --> DIR
  INC --> DIR
  REP -- ReportSource --> INC
  REP -- ReportSource --> ALR
  ONC --> DIR
  IDN -- TeamMembershipListener --> ONC
  IDN -- team links, team roles --> DIR
  TOOLS --> ONC
  ALR -- AlertLifecycle port --> ESC
  ESC -- who is on call --> ONC
  ESC -- PolicyReader --> POL
  IDN -- AuditTrail --> AUD
  POL -- AuditTrail --> AUD
  AGT -- AuditTrail --> AUD
  TOOLS -- AuditedTools --> AUD
```

| Context | Package | Responsibility | Brief |
|---|---|---|---|
| Incidents | `mayday.incidents` | Incident aggregate, timeline, postmortem, resolution, runbook | [incidents.md](domains/incidents.md) |
| Alerting | `mayday.alerting` | Alert intake, deduplication, automatic incidents | [alerting.md](domains/alerting.md) |
| Agents | `mayday.agents` | Agent configuration, LLM settings, MCP servers, runs, delegation, built-in agent, agent tools | [agents.md](domains/agents.md), [gateway-identity.md](domains/gateway-identity.md) |
| Policy | `mayday.policy` | Scoped settings, enforcement, change requests | [policy.md](domains/policy.md) |
| Identity and access | `mayday.identity` | Users, roles, tokens, principals, on-behalf-of, teams from identity provider groups (groups claim and SCIM 2.0) | [identity.md](domains/identity.md), [provisioning.md](domains/provisioning.md) |
| Directory | `mayday.directory` | Projects, teams, identity provider group links | [directory.md](domains/directory.md) |
| On-call | `mayday.oncall` | Schedules, rotations, overrides, who is on call | [oncall.md](domains/oncall.md) |
| Escalation | `mayday.escalation` | Escalation policies, paging, acknowledgement timeouts | [escalation.md](domains/escalation.md) |
| Runbooks | `mayday.runbooks` | Runbooks that team owners approve for agentic use on a type of alert | [runbooks.md](domains/runbooks.md) |
| Reporting | `mayday.reporting` | Metrics over incidents and alerts | [reporting.md](domains/reporting.md) |
| Tools | `mayday.adapters.mcp`, `ToolPolicy` in `mayday.agents` | Use cases as tools for MCP and the built-in agent | [mcp.md](domains/mcp.md) |
| Audit | `mayday.audit` | Audit stream: every decision, token, policy and agent action, hash chain, sinks | [audit.md](domains/audit.md) |
| Web interface | `web/` | React and shadcn-style interface | [web.md](domains/web.md) |

## Ports and adapters

```mermaid
flowchart TB
  subgraph Driving adapters
    GRPC[gRPC services, port 9090<br/>adapters/grpc/Services]
    EDGE[HTTP edges: sign-in, token exchange, alert intake<br/>adapters/http/Edges]
    MCPS[MCP server<br/>adapters/mcp/McpServer]
    OIDC[OIDC login, groups claim<br/>adapters/auth]
    SCIMA[SCIM 2.0<br/>adapters/scim]
  end
  GWEB[gRPC-Web gateway, Envoy<br/>own pods, port 8080] -- native gRPC --> GRPC
  subgraph Application
    SVC[Services of each context]
  end
  subgraph Driven adapters
    MEM[Memory + journal<br/>infrastructure/memory]
    PG[PostgreSQL<br/>infrastructure/postgres]
    LLM[Anthropic or OpenAI-compatible<br/>infrastructure/llm]
    WH[Webhook dispatcher<br/>infrastructure/dispatch]
    GW[MCP client gateway<br/>infrastructure/mcp/McpGateway]
    BUS[Event bus<br/>in-process or PgEventBus]
    AUDS[Audit sinks<br/>stdout, file, Loki, Sentinel, HTTP<br/>infrastructure/audit]
  end
  GRPC --> SVC
  EDGE --> SVC
  MCPS --> SVC
  OIDC --> SVC
  SCIMA --> SVC
  SVC -- repositories --> MEM
  SVC -- repositories --> PG
  SVC -- LlmProvider --> LLM
  SVC -- AgentDispatcher --> WH
  SVC -- ToolCatalog --> GW
  SVC -- EventBus --> BUS
  SVC -- AuditSink --> AUDS
  GRPC & EDGE & MCPS -. "call records<br/>(AuditInterceptor, AuditFilter, AuditedTools)" .-> AUDS
```

| Port | Defined in | Adapters |
|---|---|---|
| `*Repository` (18 ports) | each context | `MemoryStore`, `PostgresStore` |
| `ReportSource` | `reporting` | `MemoryStore`, `PostgresStore` (streamed incident rows and alert counts) |
| `EventPublisher`, `EventBus` | `shared` | `InProcessEventBus`, `PgEventBus` |
| `LlmProvider`, `LlmProviderFactory` | `agents` | `LlmProviders` → `AnthropicProvider` (Messages API) or `OpenAiProvider` (Chat Completions), both on `java.net.http`; `FakeLlm` with `MAYDAY_LLM_FAKE`; tests use `ScriptedLlm` |
| `CredentialProvider`, `CredentialProviderFactory` | `agents` | `Credentials` (static key, OAuth 2.0 / workload identity, token file); see [gateway-identity.md](domains/gateway-identity.md) |
| `Telemetry` | `shared` | `OtelTelemetry` (OpenTelemetry); see [observability.md](observability.md) |
| `AgentDispatcher` | `agents` | `WebhookDispatcher`; tests use `RecordingDispatcher` |
| `ToolCatalog` | `agents` | `AgentTools` (main bean: all other catalogs, audited) over `MaydayTools` and `McpGateway`; tests add `ExtraTools` |
| `SubjectRenderer` | `agents` | `JsonSubjectRenderer` (the run subject as JSON for the built-in agent prompt) |
| `DelegationTokens` | `identity` | `JwtDelegationTokens` (signed on-behalf-of tokens) |
| `AgentIdentityLookup` | `identity` | `AgentRunService` |
| `TeamMembershipListener` | `identity` | `OnCallService` (a person who leaves a team leaves its rotations) |
| `AlertAutomation` | `alerting` | `AgentRunService` |
| `AlertLifecycle` | `alerting` | `EscalationService` (an alert opened, acknowledged or resolved, or raised to a person) |
| `RunbookCoverage` | `alerting` | `AgentRunService` (the approved runbook that an automated agent follows on an alert) |
| `IncidentAlerts` | `incidents` | `AlertService` (the alerts that a declared incident raises for its teams) |
| `Pager` | `escalation` | `WebhookPager` when `MAYDAY_PAGING_WEBHOOK_URL` is set; with no pager the pages are recorded and not sent; tests use `RecordingPager` |
| `AuditSink` | `audit` | `StdoutSink`, `FileSink`, `LokiSink`, `SentinelSink`, `HttpSink`; tests use `RecordingSink` |

Contexts also use the primary ports of other contexts: `Directory`, `Identity`, `PolicyReader`, `Incidents`, `Alerts`, `OnCallSchedules`, `Runbooks` and `AuditTrail`.

| Driving adapter | Port | Clients |
|---|---|---|
| gRPC services (`adapters/grpc/Services.kt`) | 9090, h2c (TLS optional) | Scripts, services, pull agents, `grpcurl` |
| Envoy (`local/envoy/envoy.yaml`, Helm `files/envoy.yaml`) | 8443 mTLS (Helm), 8080 (local); `/mayday.v1.<Service>/<Method>` | The web interface. The gRPC-Web filter turns each call into a native gRPC call to port 9090, so interceptors and authentication are the same. Envoy checks the Keycloak token and applies RBAC first. It passes the HTTP API to port 8080. In Kubernetes it is a sidecar in each Mayday pod. |
| HTTP edges (`adapters/http/Edges.kt`) | 8080 | Browser sign-in, RFC 8693 token exchange, alert intake for monitoring tools |
| MCP server (`/mcp`) | 8080 | External agents |
| SCIM 2.0 (`adapters/scim/ScimEndpoints.kt`) | 8080, `/scim/v2` | Identity providers (Entra ID, Okta, any SCIM client) |
| Operations (Actuator) | 8080 (`/livez`, `/readyz`), 9091 | Probes, Prometheus |

The front-end (nginx, `web/nginx/`) serves the web interface, its page headers and `/config.json`. It is not part of the back-end, so it stays reachable when the back-end is down.

`ProtoJson` converts between protobuf messages and the `*Json` DTOs through the JSON names. A proto field has the JSON name of the DTO property (`team_ids` = `teamIds`). Thus one generic converter serves all services. A DTO carries only what a client may see, so secrets (for example token hashes and identity provider groups) never leave the server.

## Key interactions

### An alert fires and an agent analyzes it

```mermaid
sequenceDiagram
  participant Src as Alert source
  participant API as HTTP edge
  participant AL as AlertService
  participant POL as PolicyService
  participant INC as IncidentService
  participant AG as AgentRunService
  participant LLM as LLM provider
  participant T as MaydayTools
  Src->>API: POST /api/v1/alerts (token with alerts_ingest)
  API->>AL: ingest(signal)
  AL->>AL: deduplicate by fingerprint
  AL->>POL: alerts.auto_incident_min_severity
  AL->>INC: declareFromAlert()
  AL->>AG: onAlertCreated(alert)
  Note over AL,AG: Returns at once. The run continues on an agent executor.
  AG->>POL: agents.auto_analysis
  AG->>AG: create run (identity of the agent)
  AG->>LLM: task + tools
  LLM-->>AG: tool_use add_timeline_entry
  AG->>T: call(principal of agent)
  T->>INC: addEntry()
  LLM-->>AG: final report
  AG->>INC: timeline entry with the report
```

### A person starts an agent (on behalf of)

```mermaid
sequenceDiagram
  participant U as Person (browser)
  participant API as gRPC (through the gateway)
  participant AG as AgentRunService
  participant ID as IdentityService
  participant WH as Webhook dispatcher
  participant X as External agent
  participant M as MCP server
  U->>API: AgentRunService.StartRun {subject_ref: INC-42, action: PATCH}
  API->>AG: trigger(principal of person)
  AG->>ID: delegate(user, agent, run, 1 h)
  ID-->>AG: signed token (sub=user, act=agent)
  AG->>WH: dispatch(run, delegated token, snapshot)
  WH->>X: POST signed webhook
  X->>M: tools/call with Bearer delegated token
  M->>ID: authenticate -> principal (user RBAC, actor = agent)
  M-->>X: result
  X->>M: tools/call report_agent_run (agent token)
```

### Every call reaches the audit stream

```mermaid
sequenceDiagram
  participant A as Agent (delegated token)
  participant F as AuditFilter / AuditInterceptor
  participant Au as Authenticator
  participant T as AuditedTools
  participant S as Service
  participant L as AuditLog
  participant K as Sinks (Loki, Sentinel, ...)
  A->>F: POST /mcp tools/call update_incident
  F->>F: AuditContext(source: mcp, IP, user agent)
  F->>Au: principal(Bearer ...)
  Au-->>F: caller = agent, onBehalfOf = Ana, delegated_token
  F->>T: call(principal, update_incident)
  T->>S: update (RBAC of Ana)
  S-->>T: result or forbidden
  T->>L: emit tool:update_incident (success or denied)
  F->>L: emit http:POST /mcp
  Note over L: emit returns at once
  L->>L: writer: seq, prev, HMAC
  L-)K: batch per sink, retries with backoff
```

### Live updates across replicas

Each service publishes a `DomainEvent`. `PgEventBus` sends it to local listeners and to `pg_notify`. The other replicas receive it with `LISTEN` and give it to their `EventService.Subscribe` streams. Each browser holds one gRPC-Web stream. Alert and incident events carry the changed row as the lists show it (an allow-list of fields, at most 1 KB), so open lists patch themselves without a database query; other pages reload what an event concerns (see `docs/domains/web.md`).

## Scale

Design target: 1,000 to 10,000 incidents and alerts each day. **To be confirmed.** The first load test (one 10-core host, outage data) reached its limit at 2,000 to 3,000 users. `load/README.md` gives the test and the sizing case: a major outage, because responders need Mayday most when their systems fail.

- Tomcat serves HTTP and runs each request on a virtual thread; suspend handlers run as Kotlin coroutines. Netty serves native gRPC, and each call runs on a virtual thread. A waiting call or an open event stream costs a few kilobytes, not a platform thread. Over HTTP/1.1 each open stream also holds one TCP connection to the gateway, and a browser opens at most 6 connections to one host.
- The gateway (Envoy) runs in its own pods and scales apart from Mayday. It finds the Mayday pods through a headless service and spreads requests and gRPC streams over them (least request).
- One bus listener converts each event to protobuf once and hands it to the streams whose filter (`SubscribeRequest.types`, `subject_ids`) wants it, on one fan-out coroutine; a publisher never waits for the streams.
- The hot messages (alerts, incidents, their pages, events) and reports use direct protobuf mappers (`ProtoMappers`), checked by `ProtoMappersContractTest`. Other messages use `ProtoJson`.
- The first page of the alert and incident lists comes from a shared cache; users and tokens come from a 5-second cache.
- The gRPC server runs calls on virtual threads (Spring gRPC executor). Native connections have keepalive and age limits (`spring.grpc.server.keepalive.*`). Tomcat closes a keep-alive connection that sends nothing for 75 seconds, and the gateway closes a stream that sends nothing for 75 seconds.
- Each `EventService.Subscribe` stream has a bounded buffer of 256 events. When it is full, the buffer is emptied and the client gets one `events.resync`: a slow client reloads, and the server keeps no memory for it. Each ping (every 25 seconds, `MAYDAY_LIVE_PING_INTERVAL`) checks the credentials again, so an expired session or a disabled user ends the stream.
- JDBC calls run on the IO dispatcher with a HikariCP pool (`MAYDAY_DATABASE_POOL`). Blocking work never runs on an event loop. No connection is held for long: a borrow runs the statements and copies the raw rows, and decoding happens after the release. At most pool-size callers wait for JDBC; a caller that gets no connection in 2 seconds fails with `unavailable`. A fifth of the pool is kept for critical work (alert intake, paging), and reports use their own small pool. Each connection has `statement_timeout` 3 s, `idle_in_transaction_session_timeout` 5 s and `lock_timeout` 2 s. Lost connections, timeouts and server shutdowns are `unavailable` (retry), never `unauthenticated` or `internal`.
- List queries use keyset pagination (`number` for incidents, `(first_seen_at, id)` for alerts) and indexes.
- Report queries stream rows with a server-side cursor and a statement timeout of 15 s. They do not load all rows into memory. **To be changed:** the cursor holds a connection for the whole report; reports move to SQL aggregates.
- Writes use optimistic concurrency (`version`) instead of locks. Pull agents claim runs with `FOR UPDATE SKIP LOCKED`.
- Static assets of the front-end have content hashes and immutable cache headers. HTTP responses above 1 KiB use gzip. gRPC messages are binary protobuf.
- Settings resolution uses an in-memory cache. A `setting.changed` event clears it on all replicas.

## Security

- Authentication: OIDC with PKCE, JWT validation with JWKS (RS256, ES256), API tokens (stored as SHA-256), delegated tokens (HS256; run tokens have READ and WRITE only and stop when the run is finished).
- Prompt injection: the built-in agent gets alert and incident data as untrusted JSON in `<subject_data>`, apart from the task text.
- gRPC authentication: metadata `authorization: Bearer <token>`. Browsers send the same header with gRPC-Web, and the gateway passes it on. One interceptor reads the credentials. Each service resolves the principal and applies RBAC.
- CSRF: gRPC-Web requests need the content type `application/grpc-web+proto`. A cross-site page cannot send it without a CORS preflight, and the gateway and Mayday allow no cross-origin requests. Cookie sessions on the HTTP edges need the `X-Requested-With: mayday` header for changes.
- Native gRPC is plaintext h2c by default. In Kubernetes it listens on 127.0.0.1 and Envoy ends mTLS. Elsewhere set `spring.grpc.server.ssl.*`.
- Secrets at rest (LLM key, webhook secrets, MCP credentials) use AES-256-GCM with a key from `MAYDAY_SECRET_KEY`.
- Webhooks are signed with HMAC-SHA256 over the timestamp and the body.
- The built-in agent uses the same tools as external agents. RBAC applies to each call.
- SCIM accepts only a bearer token with the SCIM scope of an administrator. Session cookies and agents have no access. Groups of a person never leave the server.
- Audit: every authorization decision, token event, policy change and agent action goes to the audit stream with the actor and the person an agent acts for. Records are chained with HMAC-SHA256 per instance and never contain secrets or free text. See [audit.md](domains/audit.md).
