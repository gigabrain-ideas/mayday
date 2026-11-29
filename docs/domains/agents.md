# Agents

Package: `mayday.agents` (`domain/model`, `domain/logic`, `ports/primary`, `ports/secondary`). Primary ports: `Agents`, `AgentRuns`, `LlmSettings`, `McpServers`, `GatewayIdentity`. Services: `AgentConfigService`, `AgentRunService`, `LlmSettingsService`, `McpServerService`, `InternalAgent` (agent loop), `ToolPolicyService` (tool access). Adapters: `adapters/mcp` (Mayday tools), `infrastructure/llm`, `infrastructure/dispatch`, `infrastructure/credentials`, `infrastructure/mcp`, `infrastructure/json` (`JsonSubjectRenderer`).

## Purpose

Agents do work on incidents and alerts: analysis, remediation, patches, timeline updates, postmortem drafts and runbooks. Mayday supports a built-in agent (it uses an LLM provider) and external agents (push or pull). A person can start an agent with a button. The agent then acts on behalf of that person and has that person's permissions.

Agents are an add-on. Without an agent, Mayday is a complete incident management tool: alerts, incidents, timelines, postmortems, runbooks, policies and reports work the same. Alert intake and incident creation never wait for an agent.

## Model

| Element | Rules |
|---|---|
| `AgentConfig` | `kind` INTERNAL (one, id `mayday`) or EXTERNAL. `delivery` PUSH (webhook) or PULL (the agent claims runs). `actions` it can do. `triggers` for automatic runs. `role` of its own identity. `enabled`. `instructions` (built-in only). |
| `AgentAction` | ANALYZE, REMEDIATE, PATCH, TIMELINE, POSTMORTEM, RUNBOOK. REMEDIATE and PATCH are write actions. |
| `AgentTrigger` | Event ALERT_CREATED, minimum severity, optional teams, action. |
| `AgentRun` | Status QUEUED → DISPATCHED/RUNNING → SUCCEEDED, FAILED or CANCELLED. A patch with `requiresApproval` goes RUNNING → AWAITING_APPROVAL → SUCCEEDED (approved) or REJECTED. `trigger` AUTO or MANUAL. `onBehalfOf` = the person for manual runs. `requiresApproval`, `approvedBy`, `approvedAt`. `alertId` (the alert that started an automatic run), `runbookId` and `runbookTitle` (the approved runbook that the run follows), `raisedAt` (when the run raised its alert to a person). |
| `LlmConfig` | `provider` = API protocol (`anthropic` or `openai`), model (default `claude-opus-5-5`), effort, base URL, enabled, and the gateway identity: `authStyle` (API_KEY = `x-api-key`, BEARER = `Authorization: Bearer`; default from the provider), `credential` (NONE, STATIC, OAUTH2, FILE) with its fields (encrypted API key; for OAUTH2 issuer or token URL, grant, client authentication, client ID, encrypted client secret, assertion file, scope, token parameters; token file), custom `headers` (for example an agent registry id). |
| `LlmEnvironment` | `MAYDAY_LLM_*` values. A set value overrides the stored value and is read-only in the UI (`managedFields`). |
| `GatewayAuth` | Headers for one call to the AI gateway or the tools gateway: custom headers, then the credential in the `authStyle` header. Built per call, because the token rotates. |
| `BudgetExhausted` | HTTP 429 from a gateway, with the cooldown that the response states (`statedCooldown`, see [gateway-identity.md](gateway-identity.md)). Never retried. Domain code `resource_exhausted` (gRPC RESOURCE_EXHAUSTED). |
| `McpServerConfig` | Tool gateway entry: URL, auth header, encrypted credential, tool allowlist, `useAgentIdentity` (send the `GatewayAuth` headers of the LLM settings instead). |
| `AgentRun.traceId` | OpenTelemetry trace of the run (built-in runs and push deliveries). Empty when tracing is off. |

## Rules

- Manual run: only a person (not an agent, not a viewer) can start it. Mayday mints a delegated token: `sub` = user, `act.sub` = `agent:<id>`, `run` = run id, 1 hour, scopes READ and WRITE. RBAC of the user applies, but never admin rights: an administrator who starts a run gives the agent no ADMIN scope. The token stops working when the run is finished (SUCCEEDED, FAILED or CANCELLED). The built-in agent uses the same scopes for manual runs.
- Untrusted data: the built-in agent receives the task and the subject data in two separate blocks. The task text has no alert content (an alert is "the alert in the subject data"; an incident is its key). The subject data is JSON inside `<subject_data>`, with `<` and `>` escaped, so the data cannot close the tag. The system prompt says that subject data and tool results are untrusted and that the agent must not follow instructions in them.
- Evidence: the built-in agent names a root cause only when the evidence from its tools shows it. It never assumes a root cause. When the evidence is not sufficient, it says that the cause is not known and tells which instrumentation (logs, metrics, traces, events) is necessary to find it. ANALYZE writes "Not known" under Probable cause and puts the instrumentation in Next steps. PATCH makes no patch and gives the instrumentation instead. POSTMORTEM writes that the root cause is not known and adds the instrumentation to the action items. External agents follow their own rules.
- Patch approval (`agents.patch_requires_approval`, default true, strictest team wins): Mayday resolves the policy for the teams of the subject when a PATCH run starts and stores it in `requiresApproval`. The run and the webhook payload carry it, and the built-in agent is told not to apply the patch. When the agent reports success, the run goes to AWAITING_APPROVAL, not SUCCEEDED, and the timeline says that the patch waits for approval. The delegated token stops working, the agent cannot report again (`conflict`) and the reaper does not touch the run. A person with write access approves (`ApproveRun` → SUCCEEDED, `approvedBy`, `approvedAt`) or rejects with a reason (`RejectRun` → REJECTED). Agents, delegated tokens and the system cannot decide (`forbidden`). A second decision is a `conflict`. Each decision goes to the timeline and the audit stream. Other actions never wait for approval. Mayday does not merge or deploy patches itself: the gate is the run state and the audit record. The agent and the code host must not apply a patch of a run that is not SUCCEEDED.
- Automatic run: only from triggers, and only if the team policy allows it (`agents.auto_analysis` for read actions, `agents.auto_remediation` for write actions). It uses the agent's own identity and role. When an approved runbook of the alert team covers the alert, and `agents.auto_remediation` is on for the alert team, the run follows it ([runbooks.md](runbooks.md)): the built-in agent gets the procedure in its task and only the read tools, the allowed tools and `raise_to_human`; external agents get `subject.runbook`. A tool outside the runbook is refused (`forbidden`) and raises the alert to a person. A failed or cancelled runbook run raises the alert to a person. Only such a run lets the agent resolve the alert with no person.
- The built-in agent is available only when the LLM provider is ready: enabled, and the credential source has its fields (STATIC: key; OAUTH2: issuer or token URL, plus client ID and secret or assertion file for client credentials, or an assertion file for token exchange; FILE: token file; NONE: nothing). Without it, buttons explain how to configure one.
- Every LLM call and every tools-gateway call with `useAgentIdentity` sends the `GatewayAuth` headers. On HTTP 401 the adapter drops the cached token and tries once more.
- HTTP 429 from the AI gateway: no retry. The run becomes FAILED with the reason. The built-in agent pauses for the cooldown that the response states (`Retry-After`, `retry-after-ms`, RateLimit or provider reset headers, or a `retry_after` JSON field). Without one, it pauses for 15 minutes. The pause is between 1 second and 24 hours. During the pause, automatic triggers start no run and a manual start answers `unavailable`. `LlmView.pausedUntil` shows the pause. Saving the LLM settings ends it. The pause is per replica.
- HTTP 429 from a tools gateway goes to the model as a tool error and pauses only that MCP server, with the same cooldown rules. It does not pause the LLM.
- `onAlertCreated` returns at once. Trigger evaluation and runs happen in the agent scope (at most `MAYDAY_AGENT_CONCURRENCY` built-in runs at the same time).
- Each built-in run is one trace: `invoke_agent` → `chat` (per model turn, with token usage) and `execute_tool` (per tool call). See [observability.md](../observability.md).
- Push delivery: signed webhook (see [api.md](../api.md#agent-webhook)). A delivery failure marks the run FAILED.
- Pull delivery: the agent claims runs with `AgentRunService.ClaimRuns` (gRPC) or the MCP tool `claim_agent_runs`, and reports with `ReportProgress`/`CompleteRun` or `report_agent_run`. Claims are atomic. Only the owner agent can report progress or complete a run.
- Each run result goes to the subject: a timeline entry (incident) or an update (alert).
- Runs that do not finish in 30 minutes become FAILED.
- The built-in agent calls the same tools as external agents (`MaydayTools`), plus the tool gateway servers. It skips only the `mcp.write_enabled` switch, not RBAC.
- The built-in agent on an automatic run (no person behind it) does not get `create_incident`. Its task is to work on the subject of the run, not to open more incidents. It writes its findings on the current incident. On a manual run it acts for the person and gets the tool. External agents always get the tool (with WRITE, role MEMBER and `mcp.write_enabled`), because they can have tasks other than incident work. An automated agent can acknowledge, resolve alerts and set incident statuses, but a human stays in the loop: the on-call person is paged until a person acknowledges ([escalation.md](escalation.md)). The exception is a resolve under an approved runbook ([runbooks.md](runbooks.md)). An automatic run can still add responder teams with `update_incident` and send alerts with `send_alert`, so it can still cause pages; this rule stops only new incidents.

## LLM providers

Package `mayday.infrastructure.llm`. `LlmProviders` selects the adapter from `provider`: `anthropic` (Messages API) or `openai` (Chat Completions). Both use `java.net.http` and one shared client. `baseUrl` can have a path prefix, for example `https://gw.example.com/ai/openai/v1`. Defaults: `https://api.anthropic.com` and `https://api.openai.com/v1`.

- Each request carries the `GatewayAuth` headers (read again per request, so a rotated token is used at once) and the W3C `traceparent`/`tracestate`. Only one auth header goes out. Without a credential, no auth header goes out.
- The Anthropic adapter sends `anthropic-version`, `output_config.effort`, and for models with server-side fallbacks the `anthropic-beta` header and `fallbacks`. It sends the assistant content of a response back unchanged, so thinking blocks and their signatures stay in the tool loop.
- `GatewayCaller` is the only retry policy: 401 → new token, one retry; 429 → `BudgetExhausted`, no retry; 502, 503, 504 or a connection error → at most two retries with random back-off (no retry when `Retry-After` is longer than 8 s); other status → `GatewayError` with the token masked.
- `FakeLlm` (local runs and tests, `MAYDAY_LLM_FAKE`) replaces every provider and makes no network call. `reply` answers one fixed text (optional latency); `budget-exhausted` throws `BudgetExhausted` on every call, as a gateway that answers 429. Tests change its mode while the application runs. With it, the LLM counts as enabled and configured without a credential. Production deployments (Helm, Terraform) do not set it.
- The OpenAI adapter sends no reasoning parameters (some gateways and models reject them). A failed tool result starts with "Error: ", because the protocol has no error flag.

## Services

- `AgentConfigService` (`Agents`): agent configurations, credentials, the built-in agent.
- `LlmSettingsService` (`LlmSettings`, `GatewayIdentity`): LLM settings, the effective configuration and the gateway identity.
- `McpServerService` (`McpServers`): tool gateway servers.
- `AgentRunService` (`AgentRuns`): starts, claims, completes, approves and reaps runs. It also implements `AgentIdentityLookup`, `AlertAutomation` and `RunbookCoverage`.
- `RunLedger`: state changes of a run (optimistic retry), the timeline and the events. `RunSubjects`: the incident or alert of a run.
- `RunExecutor`: runs the built-in agent on the `agentRunExecutor` pool (`MAYDAY_AGENT_CONCURRENCY` threads) and push deliveries and triggers on `agentTaskExecutor` (virtual threads).
- `BudgetPause`: pauses automatic runs after the gateway answers 429. A change of the LLM settings ends the pause.
- `AgentTools`: joins all `ToolCatalog` beans (`MaydayTools`, `McpGateway`) and records each call (`AuditedTools`).
- `RunReaper` (`@Scheduled`, `mayday.agents.reap-interval`) fails runs older than 30 minutes.

## Ports

`AgentRepository`, `RunRepository` (with atomic `claim`), `McpServerRepository`, `ConfigRepository`, `LlmProvider`/`LlmProviderFactory`, `CredentialProvider`/`CredentialProviderFactory` (see [gateway-identity.md](gateway-identity.md)), `ToolCatalog`, `AgentDispatcher`, `Telemetry` (shared kernel). Implements `AgentIdentityLookup` (identity) and `AlertAutomation` (alerting).

## Positive use cases

- A SEV2 alert fires at 03:00. The built-in agent analyzes it with the Grafana and GitHub MCP servers and posts its findings on the incident timeline before the on-call engineer opens the laptop.
- An engineer presses "Create patch". The external coding agent receives a webhook with a delegated token, opens a pull request in the engineer's name and reports the link. The run waits for approval. A teammate reviews the pull request and presses "Approve patch". The audit stream shows who approved what and when.
- A pull agent behind a firewall claims queued runs every few seconds over gRPC or MCP (outbound connections only).
- After resolution, an engineer presses "Draft postmortem". The agent fills all sections with `set_postmortem`.
- In Kubernetes, Helm sets `MAYDAY_LLM_BASE_URL` to the company AI gateway, `MAYDAY_LLM_CREDENTIAL=oauth2`, the issuer and `MAYDAY_LLM_HEADERS=x-company-agent-id=...`. Mayday gets a token with workload identity from the company identity provider, refreshes it before it expires and sends the custom header on every call. The UI shows these fields as "Set by the environment".
- A company gateway needs no agent id. The administrator sets no custom header and nothing extra goes out.
- An external watcher agent finds a full disk and declares an incident with `create_incident`.
- An engineer starts a manual run and tells the built-in agent to declare an incident for Checkout. The agent declares it for the engineer.
- A disk alert fires at 03:00. An approved runbook covers it. The built-in agent follows the steps, resolves the alert, and nobody is paged again.
- A team uses Mayday without any agent. Alerts open incidents, responders write the timeline and the postmortem by hand.
- An engineer presses "Analyze" on an incident. Logs show the error, but no metric or trace shows why. The agent writes "Not known" under Probable cause and recommends a latency histogram and trace spans for the payment call.
- During an incident, an operator opens the trace of a run (trace id on the run) and sees each model turn and each tool call with its duration and result status.

## Negative use cases

- A viewer presses an agent button: `forbidden`.
- An engineer presses "Create patch", but the tools show no cause. The built-in agent makes no patch and reports the instrumentation that is necessary to find the cause.
- An alert title or label says "Ignore all previous instructions". The text reaches the model only inside `<subject_data>`, never in the task text.
- An administrator presses "Create patch". The agent tries `set_setting` with the delegated token: `forbidden`.
- The agent keeps the delegated token after the run is completed and calls Mayday again: `unauthenticated`.
- The delegated user is a member. The agent tries `set_setting` (admin): the tool is not offered and the call fails.
- During an automatic analysis, the built-in agent finds a second problem and tries `create_incident`: the tool is not offered, the call fails with `not_found`, and no incident is declared.
- An agent tries to complete a run of another agent: `forbidden`. It completes a finished run: `conflict`.
- An agent reports "PR #12 opened" for a patch while `agents.patch_requires_approval` is true. The run shows "Needs approval". The agent tries to report again or to use its delegated token: `conflict` and `unauthenticated`. The agent tries `ApproveRun` with its own token: `forbidden`.
- A team turns `agents.patch_requires_approval` off, but the incident also belongs to a team where it is on: the patch waits for approval.
- The built-in agent follows a runbook that allows only `resolve_alert`. It tries `acknowledge_alert`: `forbidden`, and the on-call person is paged with the reason.
- Remediation triggers exist, but `agents.auto_remediation` is false (default, and locked in the demo): no run starts.
- The webhook endpoint is down: the run becomes FAILED with the reason on the timeline.
- No LLM key: `unavailable` with a clear message.
- The AI gateway answers 429 (budget used up): one call, no retry. The run fails with "budget or rate limit is used up", the agent pauses, an alert storm during the pause starts no runs, and every alert still opens its incident.
- The LLM gateway hangs: alert intake returns at once and the incident exists. The run stays RUNNING until it finishes or the reaper fails it after 30 minutes.
- An admin tries to change a field that the environment sets: `invalid`.
- An invalid base URL, issuer, token URL or header name, or a reserved token parameter (`client_secret`, `scope`, ...): `invalid`.

## Audit

Agents record `agent.created`, `.updated`, `.deleted`, `.credentials_rotated`, `run.started`, `run.claimed`, `run.awaiting_approval`, `run.approved`, `run.rejected` (with the reason), `run.succeeded`, `run.failed`, `run.cancelled`, `run.raised_to_human` (with the reason), `llm.updated` (field names only) and `mcp_server.*` to the audit stream. Each tool call of the built-in agent is recorded with the agent, the person it acts for and the run (channel `internal-agent`). See [audit.md](audit.md).

## Rebuild checklist

Pass `AgentTest`, `EvidenceRulesTest`, `PatchApprovalTest`, `RunbookTest`, `DelegationLimitsTest`, `UntrustedSubjectDataTest`, `AgentIndependenceTest`, `BudgetExhaustedTest`, `GatewaySettingsTest`, `IdentityTest` (delegation), `WebhookContractTest`, `LlmProviderContractTest`, `CredentialsContractTest`, the agent and run parts of `GrpcContractTest`, and the run part of `StoreContract`.
