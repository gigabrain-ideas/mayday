# Testing

Mayday uses contract tests at each port and boundary, and domain tests for each bounded context.

```mermaid
flowchart LR
  SC[StoreContract] --> M[MemoryStore]
  SC --> J[MemoryStore + journal]
  SC --> P[PostgresStore]
  GC[GrpcContractTest] --> G[gRPC services on a network port]
  WC[GrpcWebContractTest] --> B[gRPC-Web bridge on the HTTP port]
  EC[HttpEdgesContractTest] --> E[HTTP edges, MCP, static files, probes]
  PJ[ProtoJsonContractTest] --> C[ProtoJson converter and proto files]
  HC[WebhookContractTest] --> WH[WebhookDispatcher]
  SCT[ScimContractTest] --> SC[SCIM 2.0 endpoints]
  OGS[OidcGroupSyncContractTest] --> KC[Keycloak container + OIDC adapter]
  ASC[AuditSinkContract] --> AS1[StdoutSink, FileSink]
  ASC --> AS2[HttpSink, LokiSink, SentinelSink<br/>against a local HTTP destination]
  ALC[AuditLogContractTest] --> AL[AuditLog: queue, chain, retries]
  AST[AuditStreamContractTest] --> AE[Real server: gRPC, gRPC-Web, HTTP, MCP, agent records]
  DT[Domain tests] --> S[Services with fakes]
  UC[UseCaseTest] --> UI[Web interface in Chromium<br/>against the real server]
```

## Suites

| Suite | File | What it proves |
|---|---|---|
| `StoreContract` | `contract/StoreContract.kt` | Behavior that every storage adapter must have: monotonic numbers, optimistic concurrency, keyset pagination, filters, ordering, unique emails, atomic and concurrent run claims |
| `MemoryStoreContractTest`, `JournaledMemoryStoreContractTest`, `PostgresStoreContractTest` | `contract/StoreAdapters.kt` | Each adapter passes the contract. The journal test also checks restart recovery. |
| `PgEventBusContractTest` | `contract/PgEventBusContractTest.kt` | Events reach the other replica with their trace context; a replica that lost its LISTEN connection gets `events.resync` |
| `PoolMetricsContractTest` | `contract/StoreAdapters.kt` | The PostgreSQL pool reports `hikaricp.connections.*` (active, idle, pending, max, acquire time) to the meter registry |
| `GrpcContractTest` | `contract/GrpcContractTest.kt` | Native gRPC: credentials (bearer token, session cookie, none), status codes and the `mayday-error-code` trailer, `locked` = `FAILED_PRECONDITION`, incident list and patch semantics, timeline and documents, alerts, policy and change requests, directory and user RBAC, token and agent secrets shown once, delegated runs, pull agents, reports, `EventService.Subscribe`, token scopes, stream filters by type and subject, at most ten streams per user, the stream of a disabled user ends at the next ping, native calls run on virtual threads |
| `GrpcWebContractTest` | `contract/GrpcWebContractTest.kt` | gRPC-Web bridge: message and trailer frames, both content types, errors as trailer frames, 404 for unknown methods, 400 for malformed frames, other content types not routed, streamed frames before the stream ends, each method is its own `uri` in request metrics, calls run on virtual threads in the in-process server |
| `GrpcApiPropertiesContractTest` | `contract/GrpcApiPropertiesContractTest.kt` | The gRPC API settings bind from the `MAYDAY_*` variables with their stable names and no placeholder in `application.yaml`; defaults; a ping interval without a unit is seconds; a value that is not a number or not positive stops the start; native connections have keepalive and age limits in `spring.grpc.server.*` |
| `MaydayPropertiesContractTest` | `contract/MaydayPropertiesContractTest.kt` | `application.yaml` holds every value of the Mayday settings; each `MAYDAY_*` variable binds to its setting by name; `ANTHROPIC_API_KEY` and `AZURE_FEDERATED_TOKEN_FILE` fill in when the `MAYDAY_*` variable is not set; `MAYDAY_PORT` moves the default public URL; a missing value or a value that is not a number stops the start |
| `HttpEdgesContractTest` | `contract/HttpEdgesContractTest.kt` | HTTP error shape, dev login cookie and safe redirects, logout, token exchange, MCP JSON-RPC and RBAC, CSRF rule (`X-Requested-With`), admin scope in token exchange with `SetAgentAdmin`, alert intake 201/200, request bodies up to 4 MB and 413 above, Alertmanager format, single-page-app fallback with security headers, health, readiness and metrics |
| `ProtoJsonContractTest` | `contract/ProtoJsonContractTest.kt` | Domain → proto → domain loses no data. Secrets (token hashes) never reach the proto. Each domain enum value has a proto value. Each proto field has a domain property with the same JSON name. Bad input is `invalid`. |
| `WebhookContractTest` | `contract/WebhookContractTest.kt` | The webhook signature and payload that push agents rely on |
| `ScimContractTest` | `contract/ScimContractTest.kt` | SCIM 2.0 with Entra and Okta request shapes: discovery, token rules (401 without token or with a cookie, 403 without SCIM scope or for a non-administrator), user create after a filter miss, 409 `uniqueness`, PATCH with string booleans, value objects and email paths, groups as teams, member add and remove, `excludedAttributes=members`, PUT, deprovisioning, `invalidFilter` |
| `OidcGroupSyncContractTest` | `contract/OidcGroupSyncContractTest.kt` | A real OpenID Connect provider (Keycloak in a container): access tokens with the groups claim create teams with owner groups, give roles, and follow group changes made with the Keycloak admin API, including a user without groups (Keycloak leaves the claim out) |
| `LlmProviderContractTest` (`AnthropicProviderContractTest`, `OpenAiProviderContractTest`) | `contract/LlmProviderContractTest.kt` | Both LLM adapters against a fake AI gateway: one auth header in the configured style, agent ID and fixed headers, `traceparent` on every call, token rotation, 401 → one refresh, 429 → `BudgetExhausted` with exactly one request, bounded 5xx retries, tool round trip, base URL with path prefix |
| `CredentialsContractTest` | `contract/CredentialsContractTest.kt` | OAuth 2.0 client secret and workload identity assertion grants, shared cache, single-flight and early refresh, invalidate, token file, no secrets in errors or spans |
| `TokenProxyContractTest` | `contract/TokenProxyContractTest.kt` | Token proxy sidecar: identity headers added and client credentials removed, 429 passed through once, 401 → one refresh, streaming |
| `McpGatewayContractTest` | `contract/McpGatewayContractTest.kt` | Tools gateway client: identity headers per request, static mode, 401 refresh, a grant refusal (`isError: true`) reaches the model unchanged, no decision on error messages, 429 pause without network I/O, isolation of a broken server, session expiry, trace context in `params._meta` |
| `LocalMonitoringContractTest` | `contract/LocalMonitoringContractTest.kt` | Browser trace relay: JSON and protobuf reach the collector `/v1/traces` unchanged, 401 without sign-in, 403 for a cookie without `X-Requested-With`, 400 for other content types, 413 above 256 KiB, 503 when the collector refuses; probes, scrapes and the relay make no server spans; the demo alert token is saved once with only `alerts_ingest` and takes in a Grafana webhook body; values that are not API tokens are refused. `HttpEdgesContractTest` checks the 404 when browser tracing is off. |
| `LocalProfileContractTest` | `contract/LocalProfileContractTest.kt` | The `local` profile points Mayday to PostgreSQL, the collector, Loki and Grafana on localhost with demo data and the fake LLM; environment variables override it; without the profile no local service, demo or fake is set |
| `TelemetryContractTest` | `contract/TelemetryContractTest.kt` | OpenTelemetry adapter: nesting across suspension and dispatchers, typed attributes, errors and cancellation, W3C headers, run links, `propagate` for work in other scopes (empty when unsampled), `TracedEventBus` stamps events and keeps a parent from another replica, a parent attribute of another trace becomes the parent with a link |
| `FakeLlmContractTest` | `contract/FakeLlmContractTest.kt` | Fake LLM: one fixed reply, 429 refusal (`BudgetExhausted`) switched while running, off by default, ready without a credential; a refused agent run keeps the request trace with failed run and `chat` spans |
| `LlmSettingsContractTest` | `contract/LlmSettingsContractTest.kt` | `MAYDAY_LLM_*` values win and lock their fields, generic OAuth 2.0 variables, invalid values, token parameter validation |
| `AuditLogContractTest` | `contract/AuditLogContractTest.kt` | The audit stream port: numbered and chained records, detection of changed, removed and forged records, arrival order does not matter, reads switch, a full queue reports `audit.dropped` with the exact count, a failing sink is retried without holding up the others, `emit` does not block, one chain per instance, the `audit-verify` exit codes |
| `AuditSinkContract` (`StdoutSinkContractTest`, `FileSinkContractTest`, `HttpSinkContractTest`, `LokiSinkContractTest`, `SentinelSinkContractTest`) | `contract/AuditSinkContractTest.kt` | Each sink delivers every record unchanged and in order (the chain verifies at the destination), special characters survive, a refused delivery throws; file rotation; HTTP headers, NDJSON and size limits; Loki push path, tenant, auth, low cardinality labels and nanosecond timestamps; Sentinel DCR stream URL, Entra bearer token, `TimeGenerated`, token refresh after 401 |
| `AuditStreamContractTest` | `contract/AuditStreamContractTest.kt` | The real server: denied and anonymous gRPC calls with caller, credential, source and reason; tokens issued and revoked without the secret; policy values before and after; agent admin opt-in and reset; token exchange and MCP tool calls with agent and on-behalf-of; refused hidden tools; built-in agent tool calls with the run; HTTP intake and sign-in; gRPC-Web source; spoofed source headers ignored; a client that closes its live stream is not a failure; status RPC for administrators only; the whole stream verifies |
| `PoolContractTest` | `contract/PoolContractTest.kt` | The database pool keeps connections short: a statement over the 3 s statement timeout is cancelled by the server and is `unavailable`; a caller that gets no free connection fails with `unavailable` in under 2.5 s; critical work gets a reserved connection when reads hold the others; list queries go on while every report connection is busy; an error in the statement itself stays the same error; each borrow reports its hold time |
| `PgEventBusContractTest` | `contract/PgEventBusContractTest.kt` | Events reach the other replica; a replica that lost its LISTEN connection gets `events.resync` and later events; an event too large for NOTIFY reaches the other replica as `events.resync` |
| `StartupContractTest` | `contract/StartupContractTest.kt` | No start with the development key and a database or single sign-on; no start with dev login on a public URL that is not loopback; demo mode alone does not turn on dev login |
| `AuthenticationOutageTest` | `SecurityTest.kt` | A database outage during sign-in is `unavailable`, never `unauthenticated`; a session of a deleted user is `unauthenticated` |
| `ProtoMappersContractTest` | `contract/ProtoMappersContractTest.kt` | The direct mappers for alerts, incidents, their pages and events give the same protobuf as `ProtoJson` for thousands of random values, and a fully filled value sets every field of the message |
| `AlertTest` (list item) | `DomainTest.kt` | Alert events carry the list row: only allow-listed fields, title cut, at most 1 KB |
| `ListCacheTest`, `IntakePriorityTest` | `DomainTest.kt` | One load serves concurrent callers; a change during a load is never served from it; entries expire; alert intake runs as critical work |
| `AuthRateLimitTest` | `SecurityTest.kt` | `X-Forwarded-For` counts only behind a trusted proxy (rightmost untrusted hop); a client over its sign-in budget is refused until its bucket refills |
| `PolicyReplicaTest` | `DomainTest.kt` | Two instances on one store and event bus: direct changes and approved change requests clear the settings cache of the other instance |
| `PolicyTest`, `IncidentTest`, `AlertTest`, `IdentityTest`, `AgentTest` | `DomainTest.kt` | The rules in each product brief, including negative cases |
| `RotationTest`, `OnCallTest`, `TeamMembersTest` | `OnCallTest.kt` | Rotation math (order, wrap, before start, daylight saving, windows), override precedence and cuts, schedule and override RBAC (owners vs members), integrity rules, leaving a team |
| Alert count | `StoreContract`, `GrpcContractTest` | `count` is exact with every filter and beyond one page (130 firing alerts); `CountAlerts` follows ingest and acknowledge, needs authentication, and refuses an unknown team |
| `EscalationTest` | `EscalationTest.kt` | Policy RBAC (owners vs members), validation, administrator limit on the delay, one default per team, paging the person on call and overrides, next level after the delay, repeat and exhaustion, severity threshold, a level that reaches nobody, "Escalate now", reopen, policy deletion, parallel ticks send each page once |
| `RunbookTest` | `RunbookTest.kt` | Runbook RBAC (members draft, team owners approve as a person in the version they read, agents and delegated tokens cannot), a change needs a new approval, validation, match (team, draft, revoked, most specific), the built-in agent follows a runbook and resolves alone, an automated resolve with no runbook keeps paging until a person or the monitoring source confirms, incident close by an automated agent, coverage rules (same agent, active run, still approved, `resolve_alert` allowed), tools outside the runbook are refused and page a person, `raise_to_human`, a failed run raises once |
| `GroupClaimTest`, `GroupSyncTest`, `ProvisioningTest` | `GroupSyncTest.kt` | Groups claim parsing (list, nested path, string, missing claim, overage), automatic teams with filter and owner suffix, reconcile rules, manual changes locked by links, rotation exit on group loss, SCIM groups and users |
| `DelegationLimitsTest`, `UntrustedSubjectDataTest`, `AlertIngestScopeTest`, `AgentAdminExchangeTest`, `AgentAdminOptInResetTest` | `SecurityTest.kt` | Delegated run tokens have no ADMIN scope and stop when the run is finished; token exchange keeps ADMIN only with the organization setting and the user's opt-in, agents cannot opt in for the user, and turning the organization setting off clears every opt-in; alert content reaches the model only as untrusted data, apart from the task; ingest-only tokens send alerts only for the teams of their owner |
| `AgentIndependenceTest`, `BudgetExhaustedTest`, `GatewaySettingsTest` | `AgentGatewayTest.kt` | Alerts and incidents work with no agent, a hanging agent or a failing agent; 429 makes one call and pauses the agent; settings and identity headers |
| `TracingTest`, `TracingServerTest` | `TracingTest.kt` | Agent run trace tree and stored trace ID; a run started in a request continues the request trace; agent triggers are children of `alert.ingest`; domain events carry the publishing span; server spans for HTTP, gRPC and gRPC-Web on the PostgreSQL store (calls resume on IO threads); no export without an endpoint; every MCP method is a span, `_meta.traceparent` continues the caller trace, MCP over HTTP reaches the domain span |
| `UseCaseTest` | `e2e/UseCaseTest.kt` | The main flows of work in the web interface. See [Use-case tests](#use-case-tests). |

`ServerContract` (`contract/ServerSupport.kt`) starts the real Spring Boot application on random HTTP and gRPC ports, with memory storage, `FakeLlm` and `RecordingDispatcher`. Both servers listen on `127.0.0.1` only. On a wildcard address, another local server (an IDE, a fake gateway in another test) could bind `127.0.0.1` on the same port and receive the test calls; the gRPC client then failed with "First received frame was not SETTINGS". Each subclass runs the check `no other loopback listener can take the ports of the test servers`. Test HTTP calls have a 30 s timeout, so a broken server fails a test instead of stopping the run. Each subclass sets its own `spring.grpc.server.inprocess.name`.

Test doubles (`TestSupport.kt`): `FakeLlm` (scripted tool calls and answers), `RecordingDispatcher` (records webhooks, can fail on request), `RecordingPager` (records escalation pages), `TestClock` (moved by hand) and `RecordingSink` (keeps every audit batch; `ServerContract` and `Fixture` use it).

## Run

```bash
make test
```

`make test` needs a running Docker engine. `OidcGroupSyncContractTest` starts one Keycloak container. `PostgresStoreContractTest` starts one disposable PostgreSQL container per test run with [Testcontainers](https://java.testcontainers.org/). Each test uses its own schema and closes its pool. The container stops when the run ends.

| Variable | Effect |
|---|---|
| `MAYDAY_TEST_DATABASE_URL`, `MAYDAY_TEST_DATABASE_USER`, `MAYDAY_TEST_DATABASE_PASSWORD` | Use this disposable database. No container starts. |
| `MAYDAY_TEST_POSTGRES_IMAGE` | Container image (default `postgres:18-alpine`, same as `compose.yaml`) |
| `MAYDAY_TEST_KEYCLOAK_IMAGE` | Container image for `OidcGroupSyncContractTest` (default `quay.io/keycloak/keycloak:26.0.7`). The realm is `src/test/resources/keycloak/mayday-realm.json`. |

Without Docker and without `MAYDAY_TEST_DATABASE_URL`, `PostgresStoreContractTest` fails. The contract is not optional.

GitHub Actions runs `./gradlew test` on Temurin 25 for each pull request to `main` and each push to `main` (`.github/workflows/test.yml`). A push with many commits gives one run on the last commit. A new commit on a pull request stops the older run of that pull request. The runner has Docker, so the PostgreSQL and Keycloak containers start there too. When a test fails, the HTML report is attached to the run as `test-reports`. Start a run by hand from the Actions tab with "Run workflow".

The demo application in `acme-shop/` has its own tests (`./gradlew -p acme-shop test`, workflow `.github/workflows/acme-shop.yml`). Its `HistoryContractTest` reads the rows of its SQL history writer with Mayday's store adapter, so a change of Mayday's row format fails that build.

## Load test

`make load` measures speed under load against one pod-sized container with the outage seed. It fails when unary reads miss p95 ≤ 50 ms, p99 ≤ 200 ms or errors ≤ 0.1 %. See [`load/README.md`](../load/README.md). Contract tests prove behaviour; the load test proves speed.

## Use-case tests

`UseCaseTest` drives the built web interface (`web/dist`) in Chromium with [Playwright for Java](https://playwright.dev/java/). `BrowserContract` starts the real server like `ServerContract` does and serves `web/dist`. The tests have the JUnit tag `e2e`. `make test` does not run them.

| # | Use case | Result |
|---|---|---|
| 1 | An administrator creates a team in Settings → Teams & projects. On-call for the team shows "No members". | Passes |
| 2 | An administrator adds three users in Settings → Users, creates a team and adds the three users in On-call → Members. | Passes |
| 3 | A monitoring tool sends an alert to `POST /api/v1/alerts` with a token. The alert is in Alerts as Firing, with its source. | Passes |
| 4 | A member declares an incident. Mayday raises an alert for the incident. The incident shows it, and the alert links back to the incident. | Passes |
| 5 | A responder sets the status of a new incident from Investigating to Identified. Details shows the Acknowledged time and the time to acknowledge, and the raised alert is acknowledged. | Passes |
| 6 | On-call with "All teams" shows who is on call now for the schedules of every team. | Passes |
| 7 | An automated agent acknowledges an alert. The alert shows "By an agent · waiting for a person" and the Acknowledge button. A person acknowledges and the button goes away. | Passes |
| 8 | A team owner writes a runbook on On-call → Runbooks for agents and approves it. An automated agent that follows it resolves a covered alert: the alert shows "Resolved under an approved runbook" and no Acknowledge button. The agent resolves another alert with no runbook: the alert shows "Resolved by an agent · waiting for a person". A person acknowledges and the badge goes away. | Passes |
| 19 | Open Alerts and Incidents lists show a new, acknowledged and resolved alert and a new incident from the live events, with no list request. | Passes |

Negative cases stay in the contract and domain tests. Use-case tests show that the flows work end to end.

```bash
make e2e
```

`make e2e` builds the web interface, then runs `./gradlew e2e`. After a first build, `./gradlew e2e` is enough. Needs Java. The first run downloads the Playwright browsers to the user cache.

| Variable | Effect |
|---|---|
| `HEADED=1` (`MAYDAY_E2E_HEADED=true`) | Opens a visible browser, so you can see each step. |
| `SLOWMO=<ms>` (`MAYDAY_E2E_SLOWMO`) | Delay before each browser action. Default 400 ms when headed, 0 when headless. |

```bash
make e2e HEADED=1 SLOWMO=800
```

A failed test keeps a Playwright trace with screenshots and DOM snapshots in `build/e2e/`. Open it at https://trace.playwright.dev or with `npx playwright show-trace <file>`.

A new use case: add a test to `UseCaseTest` (or a new subclass of `BrowserContract` with its own `spring.grpc.server.inprocess.name`). Find elements by role, placeholder or text, as a user does. `card(title)` finds a card by its header title; the interface has no landmark role for cards.

## A new adapter

1. Implement the port.
2. Add a subclass of the contract (for example `class RedisStoreContractTest : StoreContract()`).
3. The adapter is ready when the contract passes.

A new driving adapter (for example another protocol) gets its own contract suite on top of `ServerContract`.
