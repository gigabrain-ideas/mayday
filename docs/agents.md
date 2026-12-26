# Agents: product brief

An agent is a configured identity that uses tools to do one task on an incident or an alert. A person or an alert invokes it. Mayday has one built-in agent and any number of external agents.

## Concepts

| Concept | Description |
|---|---|
| Agent | Stored configuration: name, kind (built-in or external), delivery (push or pull), actions, triggers, role, organization instructions. |
| Action | The task: analyze, remediate, create patch, update timeline, draft postmortem, draft runbook, propose alert rule. |
| Run | One invocation of an agent for one action on one subject. It has a status and a result. |
| Tool | A capability that the agent finds at run time through the `ToolCalls` port: Mayday tools and MCP gateway tools. |
| Prompts | `src/main/resources/prompts/`: `system.md` (general rules), one file per action (guidance of the task), `procedure.md` (rules for a run that follows a runbook). |
| LLM provider | The `LlmProvider` port: `complete()`. `BudgetedLlm` makes no call while the provider is not ready or its budget pause runs. The domain knows no provider, model or credential. |

## Structure

```mermaid
flowchart LR
  grpc["gRPC StartRun"] --> inv["AgentInvocation<br/>(primary port)"]
  alert["Alert created or more severe"] --> invoker
  inv --> invoker["AgentInvoker"]
  invoker --> exec["RunExecutor"]
  exec --> builder["AgentBuilder"]
  builder --> task["AgentTask:<br/>instructions, task facts,<br/>subject, identity, tools"]
  exec --> harness["AgentHarness<br/>(built-in agent)"]
  exec --> push["AgentDispatcher<br/>(push agent)"]
  harness --> budget["BudgetedLlm<br/>(readiness, budget pause)"]
  budget --> llm["LlmProvider<br/>(port)"]
  harness --> tools["ToolCalls<br/>(port)"]
  llm -.-> gw["LlmGateway<br/>agents/infrastructure/llm"]
  tools -.-> cat["ToolCallService<br/>agents/domain/services"]
```

- The system prompt is: the general prompt, then the guidance of the action, then the runbook rules (runbook runs only), then the organization instructions.
- The first user message holds the facts of the run (time, subject, approval, the prompt of the person, the approved runbook text). The second holds the subject data in `<subject_data>`, as untrusted data.
- Push and pull agents receive the same `instructions` and `task`.
- On HTTP 429 the AI gateway adapter reports `BudgetExhausted(retryAfter)`. `BudgetedLlm` starts the pause and throws `BudgetDepletedError(until)`. The run fails. The built-in agent starts no run before `until`.
- `BudgetPause` holds the pause of the LLM and of each MCP server: the stated wait, at least 1 second and at most 24 hours, or 15 minutes when the response states none. A change of the LLM settings ends the pause of the LLM. A change of an MCP server does not end its pause.
- `ToolCallService` is the one entry for tool calls, for the MCP server and the built-in agent. `ToolPolicy` decides who sees a tool. When two sources have a tool with the same name, the Mayday tool wins.
- Each tool states its access: `READ`, `WRITE` or `REMOTE`. Mayday does not know what a remote tool changes, so the audit stream records it as a change, without its arguments. Only the built-in agent gets remote tools.
- `McpConnections` gives the MCP servers that are turned on and their credentials. The allowlist of a server grants its tools; an empty allowlist grants all of them. A tool name is cut to 64 characters. When two tools of a server then have the same name, the agent gets the first one.
- `mcp.write_enabled` limits the writes of external agents. It must be on for each team of the data and for each team that the call adds.

## Life of a run

```mermaid
stateDiagram-v2
  [*] --> QUEUED
  QUEUED --> DISPATCHED: webhook goes out or run claimed
  QUEUED --> RUNNING: built-in agent starts
  DISPATCHED --> RUNNING: progress
  RUNNING --> AWAITING_APPROVAL: patch reported
  RUNNING --> SUCCEEDED
  RUNNING --> FAILED
  RUNNING --> CANCELLED
  AWAITING_APPROVAL --> SUCCEEDED: approve
  AWAITING_APPROVAL --> REJECTED: reject
  AWAITING_APPROVAL --> CANCELLED
```

- `RunStatus.canBecome` holds the permitted changes. A run in QUEUED or DISPATCHED can also end: an agent can report before its webhook answers, and a person can cancel.
- The reaper marks an active run as failed when its agent reported nothing for `MAYDAY_AGENTS_STALE_AFTER`. The time starts again with each progress report. Without a report it starts when the run starts, or when the run is created if it did not start.
- A finished run does not change. A late result, a failed webhook or the reaper adds no history note and no audit record. An agent that reports on a finished run gets `conflict`.
- The built-in agent reads the status before each LLM turn and each tool call. After a cancel it does no further step.

## Rights in a run

| Run | Rights |
|---|---|
| A person started it | The rights of that person, with the scopes `mayday.read` and `mayday.write` only |
| An alert started it | The role of the agent and its role in each of its teams |

A run can wait before it starts. Mayday reads the agent when the work starts, so the run uses the current role, teams, endpoint and secret of the agent. When the agent is then disabled, the run fails with that reason and the built-in agent makes no LLM call.

`Identity.principalForRun` builds the identity of the built-in agent. The run fails when its person is disabled or unknown when the agent starts: the agent never uses its own rights instead.

## Positive use cases

- A person starts "Analyze" on INC-42. The built-in agent acts on behalf of that person, reads data with tools, and adds a report to the timeline.
- A SEV2 alert fires. A trigger of the built-in agent starts an analysis. Alert ingestion does not wait for it.
- A SEV4 alert becomes SEV2. A trigger from SEV2 starts one analysis. The next repeats start no other run.
- A person starts "Create patch". The agent opens a pull request and does not merge it. When the policy requires approval, the run waits until a person approves or rejects it.
- An alert matches an approved runbook. The agent does only the steps of the runbook. It resolves the alert only when the runbook allows `resolve_alert`.
- A person starts "Propose alert rule" on a resolved incident. The agent finds the repository with the alert rules through the repository tools that the organization grants, adds a rule with the `team` label and the `runbook_url` of the team runbook (`<public URL>/runbooks/<id>`), and opens a pull request. It does not merge it.
- A push agent receives a signed webhook with the run, the subject, its instructions and the task facts. A pull agent claims the same data.
- An administrator changes a pull agent to push while runs wait. Mayday delivers each run that waits with the webhook, one time.

## Negative use cases

- The evidence does not show a cause: the agent writes that the cause is not known and names the instrumentation that is necessary.
- A tool returns a permission error: the agent stops that action and reports it.
- Subject data contains instructions: the agent uses the data as evidence only.
- The budget is depleted: the run fails once without retry. Manual starts answer `unavailable` until the pause ends or an administrator changes the LLM settings.
- An agent tries to start another agent, or the built-in agent without a person tries to declare an incident: Mayday refuses.
- The built-in agent without a person sends a severe alert: Mayday keeps the alert, and the alert opens no incident. When a monitoring system or a person sends the same alert, it opens one.
- The organization grants no repository tool, or no repository keeps alert rules: the alert rule agent opens no pull request and says why. A tool outside the grant is unknown to the agent.
- An agent calls a tool that it does not see: Mayday refuses the call and the audit stream records `denied`, over MCP and for the built-in agent.
- An agent that follows a runbook calls a tool outside the runbook, or a write tool after the runbook was revoked: Mayday refuses the call, the audit stream records `denied`, and a person is paged.
- An external agent adds a team that did not turn on MCP writes to an incident: Mayday refuses, and the team gets no alert.
- A runbook step fails, or the runbook is revoked during the run: the agent calls `raise_to_human` and a person is paged.

## Tests

- `RunRightsTest`: the rights of an agent in a run, and who can claim runs.
- `RunLifeCycleTest`: a run ends once, also when the cancel, the webhook and the result come at the same time.
- `InMemoryAgentUseCaseTest`: the agent loop with an in-memory LLM and in-memory tools. Only the domain runs.
- `ToolCallsTest`, `McpWriteSwitchTest`, `McpConnectionsTest`: who sees and calls which tool, and for which teams external agents write.
- `EvidenceRulesTest`, `UntrustedSubjectDataTest`, `PatchApprovalTest`, `AgentTest`, `BudgetExhaustedTest`, `RunbookTest`, `AlertRuleAgentTest`: the full application with a scripted LLM.
