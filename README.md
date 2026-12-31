# Mayday! Mayday!

Incidents happen at 03:00. The first 15 minutes go to collecting context: which alert, which deploy, which dashboard, who is on call. Mayday gives that work to agents, so your responders start with findings instead of questions.

Mayday is an AI-first, self-hosted incident management platform.

- **Agents start before you do.** A severe alert opens an incident and an agent analyzes it with your tools (Grafana, GitHub, tickets through MCP). Its findings are on the timeline when you open the page.
- **Agents work from evidence.** The built-in agent names a cause only when your tools show it. When the evidence is not sufficient, it says so and tells which logs, metrics or traces would find the cause. The more your systems expose through MCP, the more the agent can do.
- **Agents act as you, never more.** Press "Create patch" and the agent receives a delegated token. It has your permissions, and every change shows the agent's name and yours.
- **An audit trail your SIEM trusts.** Every allowed and refused action, token, policy change and agent call goes to Microsoft Sentinel, Grafana Loki or any collector, with the actor and the person an agent acts for. A hash chain shows changed or missing records. It gives evidence for ISO/IEC 27001 access, logging and monitoring controls.
- **Less writing after the incident.** Agents keep the timeline complete, draft the postmortem, and turn your resolution notes (typed, written with a stylus, or dictated) into a runbook draft in ASD-STE100 Simplified Technical English. A team owner approves it for the next alert of that type.
- **Rules that hold.** Administrators set minimums (for example "postmortem mandatory from SEV2") that teams can make stricter but not weaker. Teams can request an exception.
- **Open to any agent.** A built-in MCP server lets Claude, coding agents and your own bots read incidents and, when allowed, write to them. Bring your own agent: set `MAYDAY_LLM_ENABLED=false` to turn off the built-in agent and give yours the access you choose.
- **Fits your AI gateway.** The built-in agent calls any Anthropic or OpenAI-compatible base URL with a short-lived token from any OAuth 2.0 identity provider (workload identity, no stored secret) and your custom headers. Tools come from the MCP tools gateway in your cloud with the same identity. When the gateway says the budget is used up (HTTP 429), the agent pauses for the stated cooldown (15 minutes if none); it never retries in a loop.
- **Agents are optional.** Without an agent, Mayday is a complete incident management tool. Alerts and incidents never wait for an agent.
- **See what the agent did.** Every agent run is an OpenTelemetry trace: each model turn, each tool call, token usage and errors. The run links to it.
- **The right person, without a spreadsheet.** Teams have on-call schedules. When someone is sick, a colleague covers for a set period with one click; team owners can plug in anyone from the team. Agents ask `get_on_call` too.
- **Nobody sleeps through a page.** Escalation policies page the person on call, then the next level when nobody acknowledges in time. Team owners configure them; administrators set the limits for all teams (for example "the next level after 15 minutes at most"). Pages go to Slack and Microsoft Teams with Acknowledge and Resolve buttons, and to your SMS or push service through one signed webhook.
- **Agents close routine alerts, people stay in charge.** A team admin approves a runbook for a type of alert (a change also needs the team that amended it last), and the team allows automatic remediation. When an agent trigger starts a run for such an alert, the agent follows the runbook and closes these alerts alone. Every other agent close keeps paging until a person acknowledges, and an agent that meets a case outside the runbook pages a person.
- **Teams stay in your identity provider.** Entra ID, Okta, Keycloak or any OIDC and SCIM 2.0 provider: groups become teams and owners, and people who leave a group leave the team and its rotations. Open standards only.
- **Runs anywhere.** One service. A laptop with no database, a VM, or Kubernetes with PostgreSQL.
- **One typed API.** gRPC with a protobuf contract for the web interface, scripts and agents.

## Example: a SEV1 with an agent

1. Prometheus Alertmanager sends `CheckoutHighErrorRate` (critical, team `checkout`) to `/api/v1/integrations/alertmanager`.
2. Mayday opens `INC-47` (SEV1), links the alert and marks the postmortem as mandatory (organization policy). The Checkout escalation policy pages Ana, the Checkout primary this week. She is on the train and does not acknowledge, so after 5 minutes Mayday pages Lee, the secondary. Lee acknowledges and the escalation stops. Later this week Lee covers Sam's shift with an override, because Sam is at a conference.
3. The built-in agent starts automatically. It calls the company AI gateway with its workload identity token, queries the metrics and deploy history through the tools gateway, and posts: *"Errors started 2 minutes after deploy v2024.11.4. The card-processor connection pool is exhausted. Probable cause: pool size reduced from 200 to 20."*
4. Ana, the incident commander, presses **Create patch**. The coding agent receives a signed webhook with a token that acts as Ana, opens a pull request that restores the pool size, and reports the link on the timeline: *"Mayday agent for Ana Responder"*.
5. The team rolls back and sets the status to **Resolved**. Mayday records the resolution time and sets the postmortem due date.
6. Ana dictates how they solved it in **Resolution** and presses **Draft runbook**: an agent drafts a team runbook for this type of alert. With **Propose alert rule**, an agent opens a pull request in the alert rules repository that adds the missing rule with a link to that runbook. She presses **Draft postmortem**, reviews the draft and publishes it.
7. On Friday, the director opens **Reports** for the Payments teams: MTTA, MTTR and postmortem compliance for the quarter.

Each step is in the audit stream: the alert intake, the agent's tool calls *as Ana*, the delegated token, the status change. Security finds them in Sentinel with one query.

If the agent's gateway budget runs out during step 3, the run fails once with "HTTP 429", the agent pauses, and steps 1, 2, 5 and 7 work the same. **View trace** on each run shows what the agent did.

## Screenshots

| | |
|---|---|
| ![Incident with agent findings](docs/screenshots/incident.png) | ![Incidents](docs/screenshots/incidents.png) |
| ![Reports](docs/screenshots/reports.png) | ![Policies with enforcement](docs/screenshots/policies.png) |
| ![On-call: who responds now, a 14-day plan with an override, team members](docs/screenshots/oncall.png) | ![Audit stream: health of each SIEM sink and what is recorded](docs/screenshots/audit.png) |
| ![Escalation policies: who is paged at each level and after how many minutes](docs/screenshots/escalation-policies.png) | ![Escalation policy editor: schedules and people per level, minutes to acknowledge, repeat, team default](docs/screenshots/escalation-policy.png) |
| ![Alert with an active escalation: pages per level and the time of the next level](docs/screenshots/alert-escalation.png) | |
| ![LLM provider set by the environment: AI gateway with OAuth 2.0 workload identity and a custom agent ID header](docs/screenshots/llm-gateway.png) | ![MCP servers: the cloud tools gateway with the agent identity](docs/screenshots/mcp.png) |

## Install and run

### Local demo

Needs Docker. Start Mayday with sample data, Keycloak, the monitoring stack and Acme Shop, a demo application that breaks on request:

```bash
make up
```

1. Open http://localhost:8080 and sign in as `admin`, password `admin-password`. The other users are `ana`, `sam`, `lee` and `vic`, each with the password `<user>-password`.
2. Open the Acme Shop control page at http://localhost:8090 and start "Payment provider outage". Alerts arrive in Mayday and open incidents in seconds.
3. Open an incident: the agent analysis is on the timeline. The alert links to the failing request in Grafana at http://localhost:3000.
4. Stop with `make down`. To start again with fresh sample data: `docker compose down -v`.

Users and their roles, the sample data, all scenarios and what to show: [docs/demo.md](docs/demo.md).

| Port | Serves |
|---|---|
| 8080 | Envoy: web interface (from the front-end container), gRPC-Web, MCP (`/mcp`), HTTP API and alert webhooks, with the Keycloak token check |
| 8082 | Mayday's HTTP port behind the gateway, on 127.0.0.1 only. Metrics and health are on the management port 9091, which only the stack reaches. |
| 9090 | Native gRPC (for example `grpcurl -plaintext localhost:9090 list`) |
| 3000 | Grafana: dashboard "Mayday performance", traces, logs and alert rules that send alerts to Mayday |
| 8090 | Acme Shop, the demo application: alert scenarios and demo load |
| 4317, 4318 | OTLP (gRPC, HTTP) for your own services and load generators |
| 5432, 3100 | PostgreSQL (`mayday`/`mayday`, database `mayday`; `MAYDAY_POSTGRES_PORT` when the port is in use) and Loki, on 127.0.0.1 only, for a Mayday in your IDE |

The monitoring stack (one `grafana/otel-lgtm` container: Grafana, Prometheus, Tempo, Loki, OpenTelemetry Collector) runs next to Mayday. Use it for load tests and to try alert rules. See [docs/observability.md](docs/observability.md#local-monitoring-stack).

### Run locally with traces, metrics and logs

1. Start Mayday, PostgreSQL and the monitoring stack: `make up`.
2. Open http://localhost:8080 and sign in as `admin` with the password `admin-password`.
3. Open an incident and click **Analyze**. The agent uses a fake LLM: it answers one fixed text after 800 ms, at no cost and with no API key.
4. Open Grafana at http://localhost:3000 (no sign-in). The home dashboard is "Mayday performance". Click a dot on a latency graph to open the trace of that request.
5. Find traces in **Explore → Tempo** with TraceQL, for example `{ span.mayday.incident.key = "INC-48" }` (all that people and agents did on one incident) or `{ name =~ "invoke_agent.*" }` (agent runs). One trace shows the click in the browser, the page, the API calls, the server spans and the agent run.
6. Alert rules in Grafana send alerts to Mayday. When `SlowHttpRequests` or another rule fires, Mayday opens an alert for the SRE team.

### Demo application: Acme Shop

Compose also starts [Acme Shop](acme-shop/README.md), a demo application that Mayday monitors. It is a separate app with its own image, Grafana rules and dashboard, and it connects to Mayday only through the local stack. It writes about 60 days of past incidents and alerts into Mayday, and its control page at http://localhost:8090 starts alert scenarios (through Grafana and the alert intake) and demo load.

Change the agent mode, then start Mayday again:

```bash
MAYDAY_LLM_FAKE=budget-exhausted docker compose up -d mayday
```

| `MAYDAY_LLM_FAKE` | The agent |
|---|---|
| `reply` (default of the `local` profile) | Gets one fixed answer |
| `budget-exhausted` | Gets HTTP 429 on each call, as when the AI budget is used up. The trace shows the failed run. |
| empty (`MAYDAY_LLM_FAKE=`) | Uses your real provider, for example with `ANTHROPIC_API_KEY` |

All local settings are in the Spring profile `local`: [application-local.yaml](src/main/resources/application-local.yaml) (PostgreSQL, collector, Loki, demo data, fake LLM, Grafana links). Compose turns it on and only changes the host names to the container names. `make` creates the local credentials in `local/local.env` (never committed). Each value can still be changed with its environment variable.

**Run Mayday in your IDE** on the same stack:

1. Start PostgreSQL, Envoy, the front-end and the monitoring stack (this stops the Mayday container): `make stack`.
2. Run the main class `mayday.MaydayApplicationKt` with one environment variable: `SPRING_PROFILES_ACTIVE=local`. Or run the jar: `make local`.

Mayday then listens on port 8082 behind the gateway at http://localhost:8080, uses PostgreSQL on `localhost:5432`, sends traces to `localhost:4318` and the audit stream to `localhost:3100`. It shares the database with the compose setup: same data, same sign-in.

Stop the stack with `docker compose down`. Add `-v` to also delete the data (database, traces, metrics, logs).

### Run from source

Needs Java 21+, Node.js 22+ and Docker (the Makefile also builds with Docker when Java or Node.js are missing). `make demo` builds `build/libs/mayday.jar`, starts Envoy, the front-end and Keycloak in Docker, and starts Mayday with `java -jar` on port 8082. Open http://localhost:8080.

```bash
make demo
```

`make test` also needs Docker. It starts one PostgreSQL database and one Keycloak identity provider for all test processes and removes them when the run ends.

```bash
make test
```

`make e2e` runs the use-case tests in a browser (headless). `make e2e HEADED=1` shows the browser so you can watch each step.

```bash
make e2e HEADED=1
```

### Production

1. Set `MAYDAY_SECRET_KEY`, `MAYDAY_PUBLIC_URL`, `MAYDAY_DATABASE_URL` and the sign-in settings of your identity provider (Helm `oidc.*`, Terraform `oidc_*`).
2. Deploy with the Helm chart in [deploy/helm/mayday](deploy/helm/mayday) or the Terraform module in [deploy/terraform](deploy/terraform). The chart runs the front-end (web interface) in its own pods and Mayday with an Envoy sidecar (mTLS, token check, RBAC). A Gateway API route on one host splits the paths. Secrets can come from a vault through the External Secrets Operator.
3. Optional: connect the built-in agent to your AI gateway with `MAYDAY_LLM_*` (base URL, provider, OAuth 2.0 issuer, custom headers) or in **Settings → LLM provider**. Add MCP servers and external agents in **Settings**.
4. Optional: teams from your identity provider. Send a `groups` claim, and point your provider's SCIM app at `<public URL>/scim/v2` with an administrator token that has the SCIM scope. `MAYDAY_GROUPS_AUTO_CREATE=true` and `MAYDAY_GROUPS_FILTER=^oncall-` create teams from groups. Steps: [docs/deployment.md](docs/deployment.md#teams-from-your-identity-provider).
5. Audit stream: records go to standard output by default. Send them to your SIEM with `MAYDAY_AUDIT_SINKS=sentinel` or `loki` (or `http`, `file`) and the settings in [docs/deployment.md](docs/deployment.md#audit-stream).
6. Optional: connect Slack or Microsoft Teams for pages, buttons and commands. See [docs/slack.md](docs/slack.md) and [docs/msteams.md](docs/msteams.md). Deliver escalation pages to an SMS or push service with `MAYDAY_PAGING_WEBHOOK_URL` (and `MAYDAY_PAGING_WEBHOOK_SECRET` to sign them). Team owners create escalation policies on the **On-call** page. See [docs/api.md](docs/api.md#page-webhook).
7. Optional: send traces to your collector with `MAYDAY_OTEL_ENDPOINT`, and the spans of the web interface with `MAYDAY_OTEL_BROWSER=true`. The dashboard, alert rules and contact point in [deploy/grafana](deploy/grafana) work with any Grafana that has data sources with the uids `mimir` (Prometheus-compatible), `loki` and `tempo`.

Details: [docs/deployment.md](docs/deployment.md) (enterprise AI gateway, Kubernetes workload identity, token proxy sidecar) and [docs/observability.md](docs/observability.md).

## Connect an agent

```json
{ "mcpServers": { "mayday": { "type": "http", "url": "https://mayday.example.com/mcp", "headers": { "Authorization": "Bearer <token>" } } } }
```

The token is an access token of your identity provider: your own, so the agent acts for you, or the client credentials token of the agent's client. Write tools need the team setting `mcp.write_enabled`.

## Documentation

[docs/](docs/README.md): architecture, product brief per domain, API (gRPC, HTTP) and webhook contracts, testing, deployment, decisions. API contract: [proto/mayday/v1](proto/mayday/v1).
