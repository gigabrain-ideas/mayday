# Architecture

Mayday is one deployable service. It uses domain-driven design (DDD) for the model and hexagonal architecture (ports and adapters) for the boundaries. You can replace each adapter without a change to the domain.

The C4 diagrams (system context, containers, components, code) are in [c4.md](c4.md).

## Principles

- Each bounded context (`mayday.<context>`) is a hexagon with the same layout:
  - `application`: the driving adapters of the context (for example `organization/application/scim`, `oncall/application/scheduling`).
  - `infrastructure`: the driven adapters of the context (for example `agents/infrastructure/llm`, `oncall/infrastructure/paging`).
  - `domain/primary`: the interfaces that drive the context (use cases), and the helpers that each context needs from it: `caller()`, `Access` and the annotations `@CanRead`, `@CanWrite` and `@IsAdmin` of `organization`, and `record` of `audit`. Adapters and other contexts call only these. A read with no domain rule (a list, a lookup) is on a query port (`AlertQueries`, `IncidentQueries`, `RunQueries`, `RunbookQueries`, `EscalationQueries`, `ScheduleQueries`, `OrganizationQueries`, `AuditQueries`). The command port keeps only the use cases that apply rules.
  - `domain/secondary`: the interfaces that the context drives (repositories, providers, callbacks to other contexts).
    - `domain/secondary/inmemory`: in-memory adapters, for example the memory store and the fake LLM.
    - `domain/secondary/postgres`: the PostgreSQL adapter.
  - `domain/model`: entities, value objects, inputs and views. No framework types, except Spring Security: `Principal`, `OrgRole` and `TokenScope` use `GrantedAuthority`, and `Tokens.kt` reads the `Jwt`.
  - `domain/services`: the services. Each `@Service` implements one primary port of its context. A query service reads the repository directly and checks only read access. Small `@Component` helpers keep each service short.
- An adapter that two or more contexts use is in `mayday.shared` with the same layout: gRPC, HTTP edges, MCP server and Mayday tools, security, demo data and the token proxy in `shared/application`; JSON wire format, credentials, OAuth, cache, scheduling, storage selection and telemetry in `shared/infrastructure`. `DomainException`, `Ids` and `Page` are in `shared/domain/model`, and `EventBus`, `Store` and `Telemetry` are in `shared/domain/secondary`.
- Tests use the same layout as the code. A use-case test of a context is in `<context>/domain/primary`. A test double of a port is in the `domain/secondary/inmemory` package of the context that owns the port.
- The domain has no serialization. Each adapter owns its data transfer objects (DTOs) and converts them at the port:
  - `shared/infrastructure/json`: `*Json` DTOs, the wire format of gRPC, MCP tools, HTTP edges, run subjects and claimed runs. `toJson()` maps a domain object to its DTO; input DTOs also have `toDomain()`.
  - `shared/domain/secondary/postgres`: `Tables.kt` maps each table of the normalized schema to a Ktorm table object. `PostgresStore` queries with the Ktorm DSL and maps rows to domain objects at the port.
  - Adapter-local messages: `AuditRecordLine` (audit line; the hash of a record covers it), `PageNoticeMessage` (paging webhook), `WebhookPayload` (push agents).
- A context calls another context only through its primary port, never through its repositories.
- The domain uses Spring stereotypes (`@Service`, `@Component`) and constructor injection only. `@Lazy` on a callback port breaks a cycle between two contexts. A port with more than one adapter has one main bean; the other beans are `@Fallback`.
- Each infrastructure package has its own `@Configuration`. Spring Boot is the composition root. `MaydayApplication.kt` binds the settings and runs the start-up task only.
- Background work uses Spring executors and `@Scheduled` jobs. Built-in agent runs use a thread pool of `MAYDAY_AGENT_CONCURRENCY` threads. Push deliveries and alert triggers use virtual threads.
- Ports and services are `suspend` functions. Blocking work (JDBC, LLM and identity-provider calls) runs on the IO dispatcher.
- The API contract is in `proto/mayday/v1/*.proto`. Scripts and services use it through native gRPC. The web interface uses gRPC-Web through the gateway (Envoy), which turns each call into native gRPC.
- Each port has a contract test suite.
- Mayday keeps no sessions: each call carries its access token. Today Mayday runs as one replica, because live events, caches and the budget pause of the agents stay in one process. The target is more replicas: see [Scale](#scale).

## Rules that the build checks

`ArchitectureTest` reads the compiled classes and fails on a violation of these rules:

- The domain uses no adapter and no generated API class.
- A context uses only the domain model and the primary ports of another context. It can also implement a callback port of another context.
- The domain model uses only the domain model, the standard library and Spring Security.
- The shared package knows no context. Put a new adapter or DTO of one context in that context.

The code had violations of the last two rules before the rules existed. The files in `src/test/resources/architecture` list them, and no other violation is permitted. When you remove a violation, run the test on your machine and commit the shorter file. CI fails until you do. Do not add a line by hand.

The test does not see a `const val` of another package, because the compiler copies its value.

## Context map

```mermaid
flowchart LR
  subgraph Core
    INC[Incidents: incidents, reports]
    ALR[Alerting]
    AGT[Agents: runs, LLM settings, MCP servers]
  end
  subgraph Supporting
    POL[Policy]
    ORG[Organization: teams, projects, members, sign-in]
    HIS[History: activity of alerts and incidents]
    ONC[On-call: schedules, escalation, pages]
    RBK[Runbooks]
  end
  TOOLS[Tools: use cases as tools]
  CHAT[Chat: commands and buttons, Slack and Teams]
  AUD[Audit: stream for the SIEM]

  ALR -- opens incidents, adds timeline entries --> INC
  ALR -- ActivityLog --> HIS
  INC -- ActivityLog --> HIS
  AGT -- ActivityLog --> HIS
  HIS -- AuditTrail --> AUD
  ALR -- AlertAutomation port --> AGT
  AGT -- writes through --> TOOLS
  TOOLS --> INC
  TOOLS --> ALR
  TOOLS --> POL
  INC -- PolicyReader --> POL
  ALR -- PolicyReader --> POL
  AGT -- PolicyReader --> POL
  ORG -- AgentIdentityLookup --> AGT
  POL --> ORG
  INC --> ORG
  INC -- ReportSource reads alerts --> ALR
  ONC --> ORG
  ORG -- TeamMembershipListener --> ONC
  TOOLS --> ONC
  CHAT --> ALR
  CHAT --> INC
  CHAT --> ORG
  ALR -- AlertLifecycle port --> ONC
  ONC -- PolicyReader --> POL
  RBK -- PolicyReader --> POL
  RBK --> ORG
  ORG -- AuditTrail --> AUD
  POL -- AuditTrail --> AUD
  AGT -- AuditTrail --> AUD
```

## Ports and adapters

```mermaid
flowchart TB
  subgraph Driving adapters
    GRPC[gRPC services, port 9090<br/>shared/application/grpc/Services]
    EDGE[HTTP edges: MCP, alert intake<br/>shared/application/http/Edges]
    MCPS[MCP server<br/>shared/application/mcp/McpServer]
    OIDC[OIDC login, groups claim<br/>identity/application/security]
    SCIMA[SCIM 2.0<br/>identity/application/scim]
  end
  GWEB[gRPC-Web gateway, Envoy<br/>sidecar in the Mayday pod] -- native gRPC --> GRPC
  subgraph Application
    SVC[Services of each context]
  end
  subgraph Driven adapters
    MEM[Memory<br/>shared/domain/secondary/inmemory]
    PG[PostgreSQL<br/>shared/domain/secondary/postgres]
    LLM[Anthropic or OpenAI-compatible<br/>agents/infrastructure/llm]
    WH[Webhook dispatcher<br/>agents/infrastructure/dispatch]
    GW[MCP client gateway<br/>agents/infrastructure/mcp/McpGateway]
    BUS[Event bus<br/>in-process]
    AUDS[Audit sinks<br/>stdout, file, Loki, Sentinel, HTTP<br/>audit/infrastructure]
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
  SVC -- AuditDelivery --> AUDS
  GRPC & EDGE -. "call records<br/>(AuditInterceptor, AuditFilter)" .-> SVC
```

| Driving adapter | Port | Clients |
|---|---|---|
| gRPC services (`shared/application/grpc/Services.kt`) | 9090, h2c (TLS optional) | Scripts, services, pull agents, `grpcurl` |
| Envoy (`local/envoy/envoy.yaml`, Helm `files/envoy.yaml`) | 8443 mTLS (Helm), 8080 (local); `/mayday.v1.<Service>/<Method>` | The web interface. The gRPC-Web filter turns each call into a native gRPC call to port 9090, so interceptors and authentication are the same. Envoy checks the Keycloak token and applies RBAC first. It passes the HTTP API to port 8080. In Kubernetes it is a sidecar in each Mayday pod. |
| HTTP edges (`shared/application/http/Edges.kt`) | 8080 | MCP, alert intake for monitoring tools |
| MCP server (`/mcp`) | 8080 | External agents |
| Slack (`chat/application/slack/SlackEndpoints.kt`) | 8080, `/slack/commands`, `/slack/interactions` | Slack. The signature of Slack replaces the access token. |
| Microsoft Teams (`chat/application/msteams/MsTeamsEndpoints.kt`) | 8080, `/msteams/messages` | Microsoft Teams. A token of the Microsoft Bot Connector replaces the access token. |
| SCIM 2.0 (`identity/application/scim/ScimEndpoints.kt`) | 8080, `/scim/v2` | Identity providers (Entra ID, Okta, any SCIM client) |
| Operations (Actuator) | 8080 (`/livez`, `/readyz`), 9091 | Probes, Prometheus |

The front-end (nginx, `web/nginx/`) serves the web interface, its page headers and `/config.json`. It is not part of the back-end, so it stays reachable when the back-end is down.

### Storage

Both stores sit behind the same repository ports, and `StoreContract` runs the same tests against each (`MemoryStoreContractTest`, `PostgresStoreContractTest`).

```mermaid
erDiagram
  projects ||--o{ teams : groups
  teams ||--o{ user_teams : has
  users ||--o{ user_teams : joins
  incidents ||--o{ incident_teams : involves
  incidents ||--o{ alerts : links
  incidents ||--o{ activity : records
  alerts ||--o{ activity : records
  alerts ||--o| escalations : pages
  escalation_policies ||--o{ escalations : drives
  agents ||--o{ agent_runs : runs
```

- One table per entity and one table per list (labels, teams, updates, pages). Primary and foreign keys align, and no value is stored twice. The store derives these values with joins:
  - The alert IDs of an incident come from `alerts.incident_id`, oldest first.
  - The team of an escalation comes from its policy. The team of a schedule override comes from its schedule.
  - The agent name, subject label and runbook title of a run come from their rows.
  - The names of user and agent actors come from `users` and `agents`. The memory store keeps the saved name.
- An incident has its own ID. Its key (for example `INC-42`) is `key_prefix` plus `number`, and `number` is unique. Callers can name an incident by its key, its number or its ID. `IncidentQueries.byRef` and `idOf` find the incident by the number and ignore the prefix, so an old key works after the prefix changes. `IncidentKey` has the format, the prefix rule (1 to 16 letters or digits) and the parser.
- ID columns are `uuid`. The domain uses `java.util.UUID` for each ID. The API, MCP and SCIM edges parse each ID once. A value that is not a UUID is `Invalid`, and the error names the field. The stores do not validate IDs.
- An actor is one row in `actors`: kind, user or agent foreign key, reference, name and `on_behalf_of`. The check `actor_valid` accepts only complete sets. Each place that says who did something has one foreign key to it. The SQL function `actor_id` gives the id of an actor and adds the row when it is new, in the statement that needs it. When an agent is deleted, its actor rows go first; history that refers to them refuses the delete.
- History is never deleted. A team, project, agent, runbook, schedule or escalation policy that incidents, alerts, activity entries, runs or escalations refer to cannot be deleted: both stores answer `Conflict`. An agent trigger that is limited to a team also keeps the team: without the team, the trigger would fire for all teams. Deleting an unused one works. The settings and memberships of a team or project go with it, and the overrides of a schedule go with the schedule.
- Search uses `pg_trgm` GIN indexes on user names and e-mails, alert titles and the generated column `incidents.search` (key, space, title). A search finds the literal text in any case: `%`, `_` and `\` are usual characters.
- Activity (the history of alerts and incidents) and escalation pages only grow. `activity.subject_type` and `subject_id` name the alert or the incident.
- Due runs and escalations are claimed with `FOR UPDATE SKIP LOCKED`, so parallel ticks claim each row once.

## Key interactions

### An alert fires and an agent analyzes it

```mermaid
sequenceDiagram
  participant Src as Alert source
  participant API as HTTP edge
  participant AL as AlertService
  participant POL as PolicyService
  participant INC as IncidentService
  participant AG as AgentInvoker
  participant B as AgentBuilder
  participant LLM as LlmProvider (LLM gateway)
  participant T as ToolCalls
  Src->>API: POST /api/v1/alerts (integration token, scope mayday.alerts)
  API->>AL: ingest(signal)
  AL->>AL: deduplicate by fingerprint
  AL->>POL: alerts.auto_incident_min_severity
  AL->>INC: declareFromAlert()
  AL->>AG: onAlertCreated(alert)
  Note over AL,AG: Returns at once. The run continues on an agent executor.
  AG->>POL: agents.auto_analysis
  AG->>AG: create run (identity of the agent)
  AG->>B: build(agent, run)
  B-->>AG: instructions, task facts, subject, tools
  AG->>LLM: instructions + task + tools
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
  participant AG as AgentInvoker
  participant ID as IdentityService
  participant WH as Webhook dispatcher
  participant X as External agent
  participant M as MCP server
  U->>API: AgentRunService.StartRun {subject_ref: INC-42, action: PATCH}
  API->>AG: AgentInvocation.invoke (security context: person)
  AG->>ID: delegate(agent, run, scopes)
  ID-->>AG: token exchange (RFC 8693) of the person's access token
  AG->>WH: dispatch(run, delegated token, subject, instructions, task)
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
  participant T as ToolCallService
  participant S as Service
  participant L as AuditLog
  participant K as Sinks (Loki, Sentinel, ...)
  A->>F: POST /mcp tools/call update_incident
  F->>F: AuditContext(source: mcp, IP, user agent)
  F->>Au: principal(Bearer ...)
  Au-->>F: caller = agent, onBehalfOf = Ana, delegated_token
  F->>T: asCaller(caller) call update_incident
  T->>S: update (RBAC of Ana)
  S-->>T: result or forbidden
  T->>L: emit tool:update_incident (success or denied)
  F->>L: emit http:POST /mcp
  Note over L: emit returns at once
  L->>L: writer: seq, prev, HMAC
  L-)K: batch per sink, retries with backoff
```

### Live updates

Each service publishes a `DomainEvent`. The in-process event bus gives it to the `EventService.Subscribe` streams. Each browser holds one gRPC-Web stream. Alert and incident events carry the changed row as the lists show it (an allow-list of fields, at most 1 KB), so open lists patch themselves without a database query; other pages reload what an event concerns.

## Scale

Design target: 1,000 to 10,000 incidents and alerts each day. **To be confirmed.** The first load test (one 10-core host, outage data) reached its limit at 2,000 to 3,000 users. `load/README.md` gives the test and the sizing case: a major outage, because responders need Mayday most when their systems fail.

One replica serves up to 1,000 concurrent users. Larger organizations need more replicas behind a load balancer. Replicas share only PostgreSQL. **Not built yet.** Until it is, run one replica:

- Live events reach only the browsers of the replica that made the change.
- Another replica can show an old list, or apply an old policy, for up to 30 seconds.
- Each replica keeps its own budget pause, so each one calls the AI gateway or the MCP server after an HTTP 429.
- A built-in agent run ends with its replica. Mayday marks it as failed after 30 to 35 minutes.
- Each replica opens up to 23 database connections (main and report pool).

Escalations, incident numbers and the runs of pull agents are safe with more replicas: PostgreSQL gives each of them to one replica only.

- Tomcat serves HTTP and runs each request on a virtual thread; suspend handlers run as Kotlin coroutines. Netty serves native gRPC, and each call runs on a virtual thread. A waiting call or an open event stream costs a few kilobytes, not a platform thread. Over HTTP/1.1 each open stream also holds one TCP connection to the gateway, and a browser opens at most 6 connections to one host.
- Envoy runs as a sidecar in each Mayday pod and sends requests and gRPC streams to the Mayday in the same pod. The Gateway of the cluster sends the traffic to the pods.
- One bus listener converts each event to protobuf once and hands it to the streams whose filter (`SubscribeRequest.types`, `subject_ids`) wants it, on one fan-out coroutine; a publisher never waits for the streams.
- The hot messages (alerts, incidents, their pages, events) and reports use direct protobuf mappers (`ProtoMappers`), checked by `ProtoMappersContractTest`. Other messages use `ProtoJson`.
- The first page of the alert and incident lists comes from a shared cache; users and tokens come from a 5-second cache.
- The gRPC server runs calls on virtual threads (Spring gRPC executor). Native connections have keepalive and age limits (`spring.grpc.server.keepalive.*`). Tomcat closes a keep-alive connection that sends nothing for 75 seconds, and the gateway closes a stream that sends nothing for 75 seconds.
- Each `EventService.Subscribe` stream has a bounded buffer of 256 events. When it is full, the buffer is emptied and the client gets one `events.resync`: a slow client reloads, and the server keeps no memory for it. Each ping (every 25 seconds, `MAYDAY_LIVE_PING_INTERVAL`) checks the credentials again, so an expired token, a disabled user, a disabled or deleted agent, or a finished run (for a run token) ends the stream. The web interface renews the token 60 seconds before it expires. Then it opens a new stream with that token, and closes the old stream after the first ping of the new one, so no event is lost. Only a page that opened after the old stream can reload once. For that moment, the tab holds two streams. When the renewal fails or Mayday refuses the new stream because the person has too many, the old stream runs until its token expires. After a stream ends, the web interface opens a new one after a random wait, and the open pages reload once, because events between the two streams are lost. When Mayday refuses the new stream as `unauthenticated`, the session is over and the web interface shows the sign-in page.
- The PostgreSQL adapter uses two Spring Boot Hikari data sources: the main pool (`MAYDAY_DATABASE_POOL`) and a small report pool (`MAYDAY_DATABASE_REPORT_POOL`). `spring.datasource.hikari.*` and `spring.datasource.reports.hikari.*` in `application.yaml` configure them. The adapter code knows only `javax.sql.DataSource`. JDBC calls run on the IO dispatcher. Blocking work never runs on an event loop. No connection is held for long: a borrow runs the statements and copies each row (Ktorm reuses one cursor), and mapping to domain objects happens after the release. A caller that gets no connection in 2 seconds fails with `unavailable`. A report scans many rows, so reports use their own pool and cannot take the connections of list and detail pages. Each connection has `statement_timeout` 3 s (reports 15 s), `idle_in_transaction_session_timeout` 5 s and `lock_timeout` 2 s. Spring's SQL exception translator classifies errors: no free connection, lost connections, timeouts, lock timeouts and server shutdowns are `unavailable` (retry), never `unauthenticated` or `internal`.
- List queries use keyset pagination (`number` for incidents, `(first_seen_at, id)` for alerts) and indexes.
- Reports read incidents in keyset batches of 500 on the report pool, with a statement timeout of 15 s. They do not load all rows into memory, and no connection is held between batches. Alert counts per day are one SQL aggregate.
- Writes use optimistic concurrency (`version`) instead of locks. Pull agents claim runs with `FOR UPDATE SKIP LOCKED`.
- Static assets of the front-end have content hashes and immutable cache headers. HTTP responses above 1 KiB use gzip. gRPC messages are binary protobuf.
- Settings resolution uses an in-memory cache. A `setting.changed` event clears it.

## Security

- Authentication: the identity provider issues every token. The web interface signs in with OIDC and PKCE. Mayday checks each JWT with the JWKS of the issuer. Run tokens come from token exchange at the identity provider: they have READ and WRITE only and stop when the run is finished.
- Prompt injection: the built-in agent gets alert and incident data as untrusted JSON in `<subject_data>`, apart from the task text. The instructions come from `prompts/*.md`: the general system prompt, then the guidance of the task. See [agents.md](agents.md).
- Mayday is an OAuth 2.0 resource server on both ports. HTTP uses `oauth2ResourceServer` of Spring Security. gRPC uses Spring gRPC security (`GrpcSecurity`): metadata `authorization: Bearer <token>`. Browsers send the same header with gRPC-Web, and the gateway passes it on. On both ports `SignIn` turns the verified JWT into the caller. A refused token ends the call. A call without a token continues without a caller.
- Authorization: the caller is in the Spring Security context. Spring gRPC, Micrometer context propagation (HTTP) and `asCaller` (MCP tools, system jobs) carry it into coroutines. Use cases have `@CanRead`, `@CanWrite` or `@IsAdmin` (method security on token scopes and the organization role, with the role hierarchy ADMIN > MEMBER > VIEWER). Team, project and owner rules stay in the domain. Adapters have no access check: projects and teams change through `OrganizationAdmin`, and a live event stream calls `Identity.requireLiveAccess` at the start and at each ping. Sign-in and SCIM change teams through `TeamDirectory`, which only the organization context uses. A refused call answers `forbidden`, or `unauthenticated` without a caller, and shows as the span `authorization.denied`.
- Outbound tokens: the Spring OAuth2 client manager gets and keeps the tokens for the LLM gateway, MCP servers and audit sinks. It gets a new token 60 seconds before the old one expires. When that fails, the old token serves until it expires. An agent run that a person starts gets a token from RFC 8693 token exchange of the person's access token, with the Spring token exchange provider.
- CSRF: gRPC-Web requests need the content type `application/grpc-web+proto`. A cross-site page cannot send it without a CORS preflight, and the gateway and Mayday allow no cross-origin requests.
- Native gRPC is plaintext h2c by default. In Kubernetes it listens on 127.0.0.1 and Envoy ends mTLS. Elsewhere set `spring.grpc.server.ssl.*`.
- Secrets at rest (LLM key, webhook secrets, MCP credentials) use AES-256-GCM with a key from `MAYDAY_SECRET_KEY`.
- Webhooks are signed with HMAC-SHA256 over the timestamp and the body.
- The built-in agent uses the same tools as external agents. RBAC applies to each call.
- SCIM accepts only a bearer token with the SCIM scope of an administrator. Agents have no access. Groups of a person never leave the server.
- Audit: every authorization decision, token event, policy change and agent action goes to the audit stream with the actor and the person an agent acts for. Records are chained with HMAC-SHA256 per instance.
