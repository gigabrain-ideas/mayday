# Local demo

The local demo runs Mayday with sample data, an identity provider, a monitoring stack and Acme Shop, a demo application that breaks on request. Use it to show Mayday or to test it on your machine.

## Start and stop

Needs Docker. From the repository root:

```bash
make up
```

The first start builds the images and takes some minutes. When all containers are up, open:

| Address | What |
|---|---|
| http://localhost:8080 | Mayday. Sign in with a user from the table below. |
| http://localhost:8090 | Acme Shop control page: scenarios and demo load |
| http://localhost:3000 | Grafana (no sign-in): dashboards "Mayday performance" and "Acme Shop", traces, logs, alert rules |
| http://localhost:8081 | Keycloak. Admin console: user `admin`, password `admin`. |

Stop the stack with `make down`. To delete all data (database, traces, metrics, logs) and start again with fresh sample data, use `docker compose down -v`.

## Users

Keycloak holds the users of the realm `mayday` ([local/keycloak/mayday-realm.json](../local/keycloak/mayday-realm.json)). The password of each user is `<user>-password`.

| User | Password | Organization role | Teams | Use in the demo |
|---|---|---|---|---|
| `admin` | `admin-password` | Admin | SRE (admin) | Policies, settings, audit stream, agents, LLM provider, MCP servers |
| `ana` | `ana-password` | Member | Checkout (admin), Billing | Incident commander, Checkout team owner, runbook approval |
| `sam` | `sam-password` | Member | SRE, Identity, Checkout | Responder on call in the Checkout and SRE rotations |
| `lee` | `lee-password` | Member | Checkout, SRE | Secondary on call, covers a shift of Sam with an override |
| `vic` | `vic-password` | Viewer | none | Read-only access |

Clients for machines (client credentials, scope `mayday.alerts`):

| Client | Secret | Use |
|---|---|---|
| `acme-shop` | `acme-shop-secret` | Acme Shop sends its direct alerts |
| `alertmanager` | `alertmanager-secret` | Grafana sends its alerts to the Alertmanager webhook |

These credentials are for the local demo only.

## Sample data

Mayday writes sample data when its store is empty (`MAYDAY_DEMO=true`):

- Projects "Payments" (teams Checkout and Billing) and "Platform" (teams SRE and Identity). The alert labels of the teams are `checkout`, `billing`, `sre` and `identity`.
- On-call schedules: Checkout Primary and Secondary (weekly: Ana, Sam, Lee) and SRE Primary (daily: Sam, Lee, Admin). An override: Lee covers Sam for two days, "Sam is at a conference".
- Escalation policies for Checkout (Primary, then Secondary, then Ana) and SRE.
- Policies: postmortem mandatory from SEV2 for the organization (minimum) and from SEV3 for Payments. Automatic remediation is off and locked.
- About 46 past incidents and an open SEV1 `Checkout API returns HTTP 502 for card payments` with alerts, a timeline and agent entries.

Acme Shop adds its own history: 30 closed incidents with alerts, timelines and postmortems, and about 120 resolved alerts of the last 60 days.

The built-in agent uses a fake LLM: it gives one fixed answer after 800 ms. To use a real provider, start Mayday with `MAYDAY_LLM_FAKE=` and `ANTHROPIC_API_KEY` (see the README).

## Acme Shop

Acme Shop is a small shop with six services: `checkout-api`, `cart` and `search` (team Checkout), `payments-gateway` and `billing-worker` (team Billing), and `identity` (team Identity). It sends metrics to Prometheus and traces to Tempo. Its Grafana rules send alerts to Mayday. Some scenarios also send alerts directly to Mayday, as Sentry, CloudWatch, a SIEM or Datadog do.

Start a scenario on the control page, or with curl:

```bash
curl -X POST localhost:8090/api/scenarios/payment-provider-outage/start
```

Stop all scenarios and the demo load:

```bash
curl -X POST localhost:8090/api/stop
```

| Scenario | Alerts come from | What you see in Mayday |
|---|---|---|
| `checkout-latency` | Grafana | `AcmeCheckoutLatencyHigh` (SEV2, Checkout) after about 2 minutes. An incident opens. |
| `payment-provider-outage` | Sentry, CloudWatch, Grafana | Two alerts at once (SEV1 Billing, SEV2 Checkout) that repeat every 30 s, and incidents. After about 2 minutes `AcmePaymentErrors` (SEV1) from Grafana. |
| `invoice-backlog` | Grafana | `AcmeQueueBacklog` (SEV3, Billing): an alert, and no incident |
| `suspicious-logins` | SIEM, Grafana | `SuspiciousLoginBurst` (SEV2, Identity) and `AcmeLoginFailures` |
| `flapping-disk` | Direct | `KafkaDiskUsageHigh` (SEV3, SRE) fires, resolves and fires again. One alert reopens. |
| `noisy-low-sev` | Datadog | SEV4 and SEV5 repeats. The count of each alert goes up. No new alerts. |
| `alert-storm` | Direct | 400 alerts in 60 s. Mayday's own Grafana rule `AlertIntakeStorm` tells the SRE team. |

Each scenario stops after its time (6 to 10 minutes) and resolves its alerts. The log on the control page links each sent alert to the alert and the incident in Mayday.

**Demo load** on the control page starts virtual users (default 1,000) that sign in and read lists, alerts and incidents. Watch the dashboard "Mayday performance" in Grafana.

Details: [acme-shop/README.md](../acme-shop/README.md).

## What to demo

1. **History and reports.** Sign in as `admin`. Open **Reports**: MTTA, MTTR, incidents by severity and team, postmortem compliance for the last 60 days.
2. **A live outage.** Start `payment-provider-outage`. In **Incidents**, new SEV1 and SEV2 incidents appear in seconds. Open one: the agent analysis is on the timeline. Open the alert and follow its link to the failing request in Tempo.
3. **Deduplication.** Start `flapping-disk` and `noisy-low-sev`. In **Alerts**, the count of each alert goes up and one alert reopens. The list does not grow.
4. **Mayday monitors itself.** Start `alert-storm`. After about 2 minutes, the alert "Alert storm in the Mayday intake" arrives for the SRE team.
5. **On call and escalation.** Open **On-call**: who responds now, the 14-day plan with Lee's override, and the escalation policies. Open an alert with an active escalation: the pages per level and the time of the next level.
6. **Policies.** As `admin`, open **Settings → Policies**: the organization minimums and the Payments setting. Sign in as `ana`: she can make the Checkout setting stricter, and she cannot make it weaker.
7. **Agents act as a person.** As `ana`, open an incident and press **Analyze** or **Create patch**. The timeline shows "Mayday agent for Ana Responder".
8. **Read-only access.** Sign in as `vic`. Vic has the viewer role: Vic reads incidents and alerts, and Mayday refuses changes.
9. **Audit trail.** As `admin`, open **Settings → Audit**. In Grafana, open **Explore → Loki** with `{service_name="mayday-audit"}`: each action with the actor.
10. **Traces.** In Grafana, open **Explore → Tempo** with `{ span.mayday.incident.key = "INC-1" }` or `{ name =~ "invoke_agent.*" }`.

Send your own alert with the token of the `acme-shop` client:

```bash
TOKEN=$(curl -s -d grant_type=client_credentials -d client_id=acme-shop -d client_secret=acme-shop-secret \
  http://localhost:8081/realms/mayday/protocol/openid-connect/token | sed -E 's/.*"access_token":"([^"]+)".*/\1/')
curl -X POST localhost:8080/api/v1/alerts -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"title":"Disk almost full on db-1","team":"sre","severity":"SEV3","source":"demo"}'
```

## When it does not work

- **Mayday is not up yet.** Acme Shop logs the HTTP error on its control page. Scenarios that use Grafana start to send alerts when Mayday is up.
- **Grafana scenarios are slow.** They need about 2 minutes (scrape interval, rule interval 30 s, `for: 1m`). Direct scenarios are immediate.
- **No sample data.** Mayday writes sample data only when its store is empty. To start again, use `docker compose down -v` and `make up`.
- **A port is in use.** Stop the other service, or set `MAYDAY_POSTGRES_PORT` for PostgreSQL.
- **Demo load answers 409.** A `make load` benchmark runs. Stop it first.
