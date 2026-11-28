# Demo: data and simulator

## Purpose

A demo of Mayday must show real behaviour: alerts that arrive through the real paths, incidents that the team rules open, deduplication, traces and dashboards. The demo has two parts:

- **Demo data**: a believable history (about 60 days) of the fictional application "Acme Shop" and of Mayday itself, written directly to the database before Mayday starts.
- **Simulator**: plays Acme Shop live. It publishes the shop's metrics and traces into the local LGTM stack, starts scenarios that send alerts to Mayday through Grafana and the alert intake, and runs demo load. A control page starts and stops all of it.

Both run only in the compose stack (`docker compose up`) and with the Spring profile `local`. Helm and Terraform never deploy them.

## Model

```mermaid
flowchart LR
  DD["demo-data (one-shot)<br/>java -jar mayday.jar demo-data"] -->|"store adapters, no intake"| PG[(PostgreSQL)]
  UI["Control page :8090"] --> SIM
  subgraph SIM["simulator (java -jar mayday.jar simulator)"]
    SH["Acme Shop metrics /metrics<br/>and traces (OTLP)"]
    SC["Scenarios"]
    LR["Demo load: LoadGen"]
  end
  SH --> ALLOY[Alloy] --> MIMIR[Mimir] --> GR["Grafana rules<br/>folder Acme Shop"]
  ALLOY --> TEMPO[Tempo]
  GR -->|"Alertmanager webhook"| MD[Mayday]
  SC -->|"POST /api/v1/alerts<br/>(sentry, cloudwatch, siem, datadog, prometheus)"| MD
  LR -->|"browser-like users"| MD
  MD --> PG
```

- **Acme Shop services**: `checkout-api`, `cart`, `search` (team Checkout), `payments-gateway`, `billing-worker` (Billing), `identity` (Identity). Metrics: `acme_http_requests_total{service,team,code}`, `acme_http_request_duration_seconds` (histogram), `acme_queue_depth{queue="invoices"}`, `acme_login_failures_total`. Every series and alert has the label `app="acme-shop"`.
- **Traces**: every 2 s one request per flow (checkout → payments-gateway, cart → search, sign-in, invoice → payments-gateway), with errors and durations from the fault values. The latest failing trace of a service is the `externalUrl` of a direct alert about it.
- **Scenario**: id, title, path (`grafana`, `direct`, `both`), subject (`acme` or `self`), minutes. A scenario sets faults and sends alerts. It stops after its minutes or on request; then it resolves every alert it sent and undoes only its own faults.

## Rules

- Demo data is written by the `demo-data` command through the store adapters (`PostgresStore`): no HTTP, no intake, no events, no audit records. Mayday does not take in past data. Compose runs the command at each start and starts Mayday only after it completed.
- The ingestion is idempotent. Every record has a deterministic id (`Demo.stableId`, a hash of a fixed name such as `incident:12`). Every time derives from one anchor: the creation time of the demo administrator, the first record written. Each record is inserted only when its id is missing; an incident is written after its alerts and timeline entries. So:
  - an empty database gets the full dataset;
  - a second run writes nothing, and every row stays as it was;
  - a run that stopped halfway is completed: the missing records get the same ids and contents (a recreated incident gets the next free number);
  - a database whose incidents the demo did not write (its first incident id is missing) gets nothing.
- Because the anchor is stored, the history does not move with time: a dataset written last week stays a week old. `make demo-reset` writes it again relative to now.
- The story: 46 closed incidents with timelines and postmortems, 1 to 3 resolved alerts behind each incident (sources Grafana, Sentry, CloudWatch), 120 resolved alerts without an incident, 4 earlier alerts of Mayday's own rules, 1 open incident and 3 open alerts.
- Mayday with `MAYDAY_DEMO=true` writes the same dataset at startup when the store is empty (the in-memory `make demo`). On PostgreSQL it writes the dataset without the story (`Demo.seed(story = false)`), which the load test seed needs unchanged.
- The simulator talks to Mayday over HTTP only. Direct alerts use the demo alert token (`alerts_ingest` scope). Grafana alerts use the contact point of the stack.
- Fingerprints are `sim-<scenario>-<rule>-<service>`, so repeats deduplicate and a flapping alert reopens.
- Demo load runs `load/LoadGen.java` (unchanged) as a child process: virtual users sign in, open the lists and read alerts and incidents at random, with live updates. Defaults: 1,000 users, 60 s ramp, 300 s; reads only. All runs use the run id `demo`, so the same virtual users come back.
- The simulator refuses demo load while a benchmark (`make load`, port 18080) answers. Demo load uses the compose stack; `make load` uses its own containers, database and network. Neither changes the other.
- The `local` profile raises the sign-in rate limit (`MAYDAY_AUTH_RATE_PER_MINUTE=100000`) for the demo load.

### Scenarios

| Id | Path | What happens in Mayday |
|---|---|---|
| `checkout-latency` | Grafana | `AcmeCheckoutLatencyHigh` (SEV2, Checkout) after about 2 min; an incident opens |
| `payment-provider-outage` | both | Sentry `PaymentProviderTimeout` (SEV1, Billing) and CloudWatch `ALB5XX` (SEV2, Checkout) at once, repeated every 30 s; `AcmePaymentErrors` (SEV1) from Grafana |
| `invoice-backlog` | Grafana | `AcmeQueueBacklog` (SEV3, Billing): an alert, no incident |
| `suspicious-logins` | both | SIEM `SuspiciousLoginBurst` (SEV2, Identity); `AcmeLoginFailures` from Grafana |
| `flapping-disk` | direct | `KafkaDiskUsageHigh` (SEV3, SRE) fires, resolves and fires again: one alert reopens |
| `noisy-low-sev` | direct | SEV4 and SEV5 repeats from Datadog: counts go up, no new alerts |
| `alert-storm` | direct, self | 400 alerts in 60 s; Mayday's own rule `AlertIntakeStorm` fires on Mayday's intake rate (SEV3, SRE) |

### Control page and API

`http://localhost:8090`: scenario cards with Start and Stop and the time left, demo load settings with live users, requests per second, p95 and errors, shop health, and a log of what was sent with links to the alert and incident in Mayday.

| Call | Use |
|---|---|
| `GET /api/state` | Scenarios, log, shop health, load state |
| `POST /api/scenarios/<id>/start`, `/stop` | Start or stop a scenario (404 for an unknown id) |
| `POST /api/load/start` | `{"users","rampSeconds","durationSeconds","writes"}`; 409 with the reason when refused |
| `POST /api/load/stop`, `POST /api/stop` | Stop the load; stop all scenarios and the load |
| `GET /metrics` | Acme Shop metrics (Alloy scrapes them) |

Make targets: `make demo-alert SCENARIO=<id>`, `make demo-calm` (stop all), `make demo-reset` (delete the PostgreSQL volume and write the demo data again).

### Settings (simulator)

| Variable | Compose value | Use |
|---|---|---|
| `SIM_MAYDAY_URL` | `http://mayday:8080` | Mayday for alerts and load (`make stack`: `http://host.docker.internal:8080`) |
| `SIM_MAYDAY_METRICS_URL` | `http://mayday:9091/metrics` | Server cost per user in the load output |
| `SIM_OTLP_ENDPOINT` | `http://alloy:4318` | Shop traces |
| `SIM_BENCHMARK_PROBE` | `http://host.docker.internal:18080/readyz` | A running benchmark blocks demo load |
| `MAYDAY_ALERT_TOKEN` | the demo alert token | Direct alerts |
| `SIM_PORT`, `SIM_MAYDAY_PUBLIC_URL`, `SIM_GRAFANA_PUBLIC_URL`, `SIM_LOADGEN_CLASSPATH` | `8090`, `http://localhost:8080`, `http://localhost:3000`, `/opt/mayday/load` | Control page, links, LoadGen classes (simulator image) |

## Positive use cases

- A sales engineer runs `docker compose up`, opens Mayday and shows 60 days of history: reports with response times, closed incidents with the alerts that opened them, and earlier alerts of Mayday's own rules.
- During the demo they start "Payment provider outage". Sentry and CloudWatch alerts arrive at once and open two incidents; two minutes later Grafana's `AcmePaymentErrors` joins. They open the alert's link and show the failing request in Tempo.
- They start "Flapping disk alert" and show that one alert reopens instead of a stream of new ones.
- They start "Alert storm" and show that Mayday's own Grafana rule tells SRE about the storm: Mayday monitors Mayday.
- They start demo load with 1,000 users and show the "Mayday performance" dashboard: requests per second, p95, live connections and the database pool.
- A developer runs `make stack` and Mayday in the IDE; the simulator sends to the IDE Mayday.

## Negative use cases

- The simulator runs without Mayday: sends fail and the log shows the HTTP error; the shop's metrics still reach Grafana.
- The database has incidents that the demo did not write (for example data that an older Mayday wrote at startup): `demo-data` writes nothing and says so. `make demo-reset` deletes the PostgreSQL volume (all local Mayday data) and starts again.
- A team in a scenario does not exist (for example after a reset without demo data): Mayday refuses the alert (`invalid`) and the log shows it.
- A benchmark runs (`make load`): demo load answers 409 and does not start.
- Grafana scenarios take about 2 minutes (scrape, rule interval 30 s, `for: 1m`, group wait 10 s); direct scenarios are immediate.
- The simulator never runs in production: its image stage (`target: simulator`) is separate, and Helm and Terraform do not reference it.

## Rebuild checklist

- `Demo.seed(app, story)`, `Demo.stableId`, `Demo.foreignData`, `DemoData.main` and `DemoData.write` (`src/main/kotlin/mayday/Demo*.kt`); the `demo-data` and `simulator` commands in `main`.
- `mayday.simulator`: `Shop`, `ShopTraces`, `Intake` (`AlertSink`, `HttpIntake`), `Scenarios` (`ScenarioRunner`, `ScenarioContext`), `LoadRunner`, `Simulator`; page `src/main/resources/simulator/index.html`.
- Grafana rules `deploy/observability/grafana/provisioning/alerting/rules-acme-shop.yaml` and `AlertIntakeStorm` in `rules.yaml`; the Alloy scrape `acme_shop`.
- Compose services `demo-data` and `simulator`, Dockerfile stages `loadgen` and `simulator`, Make targets `stack`, `demo-reset`, `demo-alert`, `demo-calm`.
- Tests: `DemoDataContractTest`, `SimulatorContractTest`, `SimulatorIntakeContractTest`.
