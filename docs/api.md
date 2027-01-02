# API and integration contracts

The API contract is protobuf: `proto/mayday/v1/*.proto`, package `mayday.v1`. Gradle generates the server stubs (grpc-java and grpc-kotlin). The web build generates the browser client from the same files.

| Port | Protocol | Use |
|---|---|---|
| 9090 (`MAYDAY_GRPC_PORT`) | gRPC over HTTP/2, plaintext h2c. TLS with `spring.grpc.server.ssl.*` or at Envoy (Helm). | Scripts, services, pull agents, `grpcurl` |
| 8080 (`PORT`) | The HTTP endpoints below | MCP clients, monitoring tools, webhooks, the gateway |
| 8080 of the gateway (Envoy) | gRPC-Web at `/mayday.v1.<Service>/<Method>` (to 9090), all other paths (to Mayday's 8080) | Web interface; the public address |

gRPC reflection and the standard gRPC health service (`grpc.health.v1.Health`) are on. The gRPC server uses the Spring gRPC properties `spring.grpc.server.*` (port, TLS, keepalive, connection age). The API settings are in [deployment.md](deployment.md#configuration).

## Services

Conventions (`common.proto`):

- A field has the JSON name of the domain property (`team_ids` = `teamIds`).
- An enum value has the enum type as prefix (`SEVERITY_SEV1` = `SEV1`). Value 0 (`*_UNSPECIFIED`) means "not set".
- Times are `google.protobuf.Timestamp`. Free-form objects (labels, run subjects) are `google.protobuf.Struct` or `map<string, string>`.
- In update messages, an unset field keeps its value. A schedule update always needs the name and the time zone. An empty list of teams or rotations keeps the current one.
- A field that starts with `can_` (and `editable`, `resettable`, `requestable` of a setting) says what the caller of this request can do with the object. The server computes it with the rule that the write call enforces. Clients show their controls from these fields and do not compute roles.

## Authentication

Mayday is an OAuth 2.0 resource server. Each call carries an access token of the identity provider (Keycloak by default): gRPC metadata `authorization: Bearer <token>`, or the same HTTP header. gRPC-Web calls arrive through the gateway with the same header. Mayday issues no tokens and keeps no sessions. The web interface signs in at the identity provider with OIDC and PKCE. `AuthService.GetAuthConfig` gives it the issuer, the client id and the scope.

| Token | Caller |
|---|---|
| Access token of a person | The person. The first sign-in creates the account, or links an account that has the same verified email and never signed in. The groups claim updates team membership. |
| Access token of a person, issued to the client of an agent | The agent on behalf of the person. The scopes of the person without `mayday.scim`, and without `mayday.admin` unless `agents.exchange_admin` and the person's `allowAgentAdmin` are on. |
| Client credentials token of the client of an agent | The agent, with the organization role of the agent |
| Client credentials token with only `mayday.alerts` | An integration of that client. It can only send alerts. |
| Run token | The agent on behalf of the person who started the run. Mayday gets it with token exchange (below). `mayday.read` and `mayday.write` only. It stops when the run is finished. |
| Access token with `mayday.scim` of an administrator | `/scim/v2` only |

Scopes: `mayday.read`, `mayday.write`, `mayday.admin`, `mayday.alerts` and `mayday.scim`. Each use case needs a scope and an organization role (ADMIN > MEMBER > VIEWER). Team leads (team role ADMIN) also manage their team, its settings and its schedules.

Errors:
- A call without a token continues without a caller. `GetAuthConfig` answers. Other calls answer `UNAUTHENTICATED`.
- An invalid or expired token answers `UNAUTHENTICATED`. A disabled account answers `PERMISSION_DENIED`.
- A missing scope or role answers `PERMISSION_DENIED` with the code `forbidden`.
- Each ID is a UUID. A value that is not a UUID answers `INVALID_ARGUMENT` with the code `invalid`, and the message names the field. An incident reference can also be its key (`INC-42`) or its number (`42`). The ORG scope ignores `scope_id`.

`AgentRun.trace_id` is the OpenTelemetry trace of the run. It is empty when tracing is off. `AgentRun.runbook_id` is the approved runbook that an automatic run follows. `Me.trace_url_template` is the value of `MAYDAY_TRACE_URL_TEMPLATE`. Replace `{traceId}` to get a link to the trace.

## gRPC-Web

- Mayday serves native gRPC only. The gateway (Envoy with its gRPC-Web filter, a sidecar in the Mayday pod) translates gRPC-Web for browsers. Thus browsers and native clients use the same services, interceptors and authentication.
- Path: `POST /mayday.v1.<Service>/<Method>` on the gateway. The gateway routes requests with a content type that starts with `application/grpc-web` to the gRPC port. All other requests go to the HTTP port.
- Unary and server-streaming calls. The response is a stream of length-prefixed frames. The status (`grpc-status`, `grpc-message`, `mayday-error-code`) is in the last frame, or in the response headers when the call fails before a message.
- An unknown method answers `UNIMPLEMENTED` (12).
- A reverse proxy in front of the gateway must not buffer responses, because `EventService.Subscribe` is a long stream.
- Mayday ends an `EventService.Subscribe` stream with `UNAUTHENTICATED` when its access token expires. To lose no event, get a new token before that, open a second stream with it, and close the first stream after the first ping of the second one. An event can arrive on both streams. After a stream ends, open it again after a short random wait, and load the data again, because events between the two streams are lost.

## HTTP endpoints

| Method and path | Purpose |
|---|---|
| `/scim/v2/Users`, `/scim/v2/Groups`, `/scim/v2/ServiceProviderConfig`, `/scim/v2/ResourceTypes`, `/scim/v2/Schemas` | SCIM 2.0 (RFC 7644) for identity providers. Errors use the SCIM error schema.|
| `POST /mcp` | MCP server. `GET /mcp` answers 405. |
| `POST /api/v1/alerts` | Alert intake: `{title, team, teams?, severity?, source?, fingerprint?, status?, description?, labels?, externalUrl?, runbookUrl?}`. `team` and `teams` hold alert labels of teams, for example `sre`. 201 when new, 200 when deduplicated. |
| `POST /api/v1/integrations/alertmanager?team=`, `POST /api/v1/integrations/grafana?team=`, `POST /api/v1/integrations/loki/api/v2/alerts` | Prometheus Alertmanager webhook, Grafana alerting webhook, and the Alertmanager API v2 for the Loki ruler. The `runbook_url` annotation is the runbook link. Response: `{"created": n, "updated": n, "rejected": n, "errors": [{"index", "error", "message"}]}`. A bad alert is skipped and listed in `errors`; when every alert is bad, the error of the first one. |
| `POST /telemetry/v1/traces` | OTLP/HTTP spans of the web interface (`application/json` or `application/x-protobuf`, at most 256 KiB). Signed-in users only. Mayday sends the body unchanged to the collector and answers 202; 404 when `MAYDAY_OTEL_BROWSER` is off, 503 when the collector refuses, 413 when too large. |
| `GET /livez`, `/readyz` | Liveness and readiness probes (also on the management port) |
| `GET /healthz` (management port 9091) | Overall health |
| `GET /metrics` (management port 9091) | Prometheus text format (Micrometer) |

## Token exchange

When a person starts an external agent, Mayday exchanges the person's access token at the identity provider (RFC 8693) with the client registration `keycloak`:

```http
POST <token endpoint of the identity provider>
Content-Type: application/x-www-form-urlencoded

grant_type=urn:ietf:params:oauth:grant-type:token-exchange&subject_token=<access token of the person>&subject_token_type=urn:ietf:params:oauth:token-type:access_token&scope=mayday.read mayday.write
```

The token id (`jti`) of the run token binds it to the run. The webhook of the run carries the token.

## Agent webhook

Mayday sends `POST <endpointUrl>` for each run of a push agent.

Headers:

```
Content-Type: application/json
X-Mayday-Event: agent_run.requested
X-Mayday-Delivery: <run id>
X-Mayday-Timestamp: <unix seconds>
X-Mayday-Signature: sha256=<hex HMAC-SHA256(secret, timestamp + "." + body)>
```

Body:

```json
{
  "event": "agent_run.requested",
  "run": { "id": "...", "action": "PATCH", "subjectKind": "INCIDENT", "subjectLabel": "INC-42", "prompt": "...", "onBehalfOf": "<user id>", "requiresApproval": true },
  "maydayUrl": "https://mayday.example.com",
  "mcpUrl": "https://mayday.example.com/mcp",
  "delegatedToken": "<JWT or null for automatic runs>",
  "subject": { "kind": "incident", "incident": { }, "timeline": [ ] },
  "instructions": "<general system prompt and the guidance of the task>",
  "task": "<facts of the run>"
}
```

The receiver must:

1. Check the signature with a constant-time compare, and refuse timestamps older than 5 minutes.
2. Answer 2xx quickly. Mayday makes up to three attempts on network errors, 429 and 5xx.
3. Use `delegatedToken` (when present) for MCP and gRPC calls. Otherwise use its own agent token. The delegated token has the scopes `read` and `write` and stops working when the run is finished.
4. Report with the MCP tool `report_agent_run`, or with `AgentRunService.ReportProgress` and `AgentRunService.CompleteRun` `{id, success, output, error}`.
5. When `run.requiresApproval` is true (policy `agents.patch_requires_approval`), do not merge or deploy the patch. A successful report moves the run to `AWAITING_APPROVAL` and ends the delegated token. A person approves (`AgentRunService.ApproveRun`) or rejects (`AgentRunService.RejectRun {id, reason}`) it in Mayday. Apply the patch only after the run is `SUCCEEDED` with `approvedBy` set.
6. When `run.runbookId` is set, follow `subject.runbook`: do only its steps and call only its `allowedTools`. Resolve the alert that started the run (`run.alertId` in the webhook) only when the runbook allows `resolve_alert`; only then does paging stop with no person. When a step fails or the runbook does not cover the case, complete the run with `success: false` and the reason: Mayday raises the alert to a person.

## Page webhook

With `MAYDAY_PAGING_WEBHOOK_URL`, Mayday sends `POST <url>` for each escalation page that reaches at least one person. Headers: `X-Mayday-Event: alert.paged`, `X-Mayday-Timestamp`, `X-Mayday-Signature` (with `MAYDAY_PAGING_WEBHOOK_SECRET`, computed as for the agent webhook) and the headers of `MAYDAY_PAGING_WEBHOOK_HEADERS`. Any answer other than 2xx, or no answer, marks the page `failed` and publishes `alert.page_failed`. Mayday does not send it again.

```json
{
  "alertId": "...", "alertTitle": "CheckoutHighErrorRate", "alertUrl": "https://mayday.example.com/alerts/...", "severity": "SEV2",
  "teamId": "...", "policyId": "...", "policyName": "Default", "level": 2, "cycle": 0, "manual": false,
  "recipients": [{ "id": "...", "name": "Lee Backend", "email": "lee@example.com" }]
}
```

Mayday sends each page once and does not retry it. A failed delivery does not stop the escalation: the next level is paged on time. The receiver answers 2xx and delivers the message (chat, SMS, push, phone call).

## Pull agents

The agent claims queued runs with its agent token: `AgentRunService.ClaimRuns {limit}` (gRPC) or the MCP tool `claim_agent_runs`. The limit is 1 to 50, and 5 when the agent states none. A push agent gets `forbidden`: its webhook delivers the runs. When an administrator changes a pull agent to push, the webhook also delivers the runs that wait. The response is a list of `{run, delegated_token, subject, instructions, task}`. `instructions` is the system prompt of the task, `task` holds the facts of the run. Each run is handed out once. The agent reports with `ReportProgress` and `CompleteRun`, or with `report_agent_run`.

## grpcurl

```bash
grpcurl -plaintext localhost:9090 list
```

```bash
grpcurl -plaintext localhost:9090 grpc.health.v1.Health/Check
```

```bash
grpcurl -plaintext -H "authorization: Bearer $MAYDAY_TOKEN" -d '{"ref": "INC-42"}' localhost:9090 mayday.v1.IncidentService/GetIncident
```

```bash
grpcurl -plaintext -H "authorization: Bearer $AGENT_TOKEN" -d '{"limit": 5}' localhost:9090 mayday.v1.AgentRunService/ClaimRuns
```

```bash
grpcurl -plaintext -H "authorization: Bearer $MAYDAY_TOKEN" localhost:9090 mayday.v1.EventService/Subscribe
```

`grpcurl` uses the standard protobuf JSON mapping: field names in lowerCamelCase, full enum names (`"SEVERITY_SEV1"`).
