# Acme Shop

A demo application that Mayday monitors. Acme Shop is a separate app: its own code, image, Grafana rules and dashboard. It is never deployed. Its only connection to Mayday is the local demo and testing stack (the root `compose.yaml` includes [compose.yaml](compose.yaml)), and there it talks to Mayday as an outside system does.

## Purpose

A demo or a local test of Mayday needs an application that breaks: alerts that arrive through the real paths, incidents that Mayday's team rules open, deduplication, traces and dashboards, and a history to show. Acme Shop gives all of it:

- **History**: about 60 days of past incidents and alerts of the shop, written into Mayday's PostgreSQL before the demo starts.
- **Live**: a small shop with services, metrics and traces. Scenarios break it, so its Grafana rules fire and send alerts to Mayday, or send alerts directly as other tools do.
- **Load**: demo load on Mayday with Mayday's load generator, to watch Mayday under load in Grafana.

![Control page](docs/screenshots/control-page.png)

![Acme Shop dashboard in Grafana during a payment provider outage](docs/screenshots/dashboard.png)

## Model

```mermaid
flowchart LR
  subgraph acme["acme-shop (this folder)"]
    H["acme-history (one-shot)"]
    S["acme-shop :8090<br/>metrics, traces, scenarios, load"]
  end
  subgraph stack["local stack (root compose.yaml)"]
    PG[(PostgreSQL)]
    A["lgtm: Collector, Prometheus,<br/>Tempo, Loki, Grafana"]
    M[Mayday]
    G["gateway: Envoy"]
    K[Keycloak]
  end
  H -->|"plain SQL, one transaction"| PG
  A -->|"scrape /metrics (label dev.local.metrics.port)"| S
  S -->|"OTLP traces"| A
  S -->|"Grafana API: folder, rules, dashboard"| A
  A -->|"Alertmanager webhook"| M
  S -->|"POST /api/v1/alerts"| M
  S -->|"LoadGen users"| G
  S -->|"accounts and tokens"| K
  G --> M
```

- **Services**: `checkout-api`, `cart`, `search` (team Checkout), `payments-gateway`, `billing-worker` (Billing), `identity` (Identity). Metrics: `acme_http_requests_total{service,team,code}`, `acme_http_request_duration_seconds`, `acme_queue_depth{queue="invoices"}`, `acme_login_failures_total`, all with `app="acme-shop"`.
- **Traces**: every 2 s one request per flow (checkout → payments-gateway, cart → search, sign-in, invoice → payments-gateway), service namespace `acme-shop`. The latest failing trace of a service is the link (`externalUrl`) of a direct alert about it.
- **Scenario**: id, title, path (`grafana`, `direct`, `both`), minutes. It sets faults and sends alerts; when it stops (after its minutes or on request) it resolves its alerts and undoes only its own faults.

## Rules

- **Grafana content** is the shop's own. At start it deploys through the Grafana HTTP API, with fixed uids (so each start updates, never duplicates):
  - folder "Acme Shop" (`acme-shop`);
  - rule group `acme-shop` (interval 30 s): `AcmeCheckoutLatencyHigh` (SEV2, checkout), `AcmePaymentErrors` (SEV1, billing), `AcmeQueueBacklog` (SEV3, billing), `AcmeLoginFailures` (SEV2, identity). Each rule has a `team` label, which Mayday's intake needs, and `app: acme-shop`;
  - dashboard "Acme Shop" (`acme-shop`): requests, error ratio, p95 by service, queue and failed sign-ins, the rules, failing traces.
  The rules are editable in Grafana (no provenance). Alerts reach Mayday through Grafana's notification policy.
- **Metrics** reach the stack through a generic container label (`dev.local.metrics.port: "8090"`); the stack has no shop-specific config.
- **History** (`acme-shop history`) writes Mayday's normalized tables with plain SQL. Every reference points to an existing row (the demo teams and the demo admin). Mayday does not take in past data, so the shop does not use Mayday's API for it.
  - It needs Mayday's schema and the teams of Mayday's demo data (checkout, billing, sre, identity). Mayday creates them before it reports ready, so compose starts `acme-history` when Mayday is healthy.
  - Idempotent: fixed ids, all rows in one transaction. When its first incident is there, it writes nothing.
  - Content: 30 closed incidents (1 to 3 resolved alerts each from Grafana, Sentry or CloudWatch, a timeline, postmortems for some SEV1 and SEV2), and 120 resolved alerts without an incident. Incident numbers come from Mayday's sequence.
  - `HistoryContractTest` reads the rows back with Mayday's own store adapter and report service; a change of Mayday's schema fails this build.
- **Direct alerts** use Mayday's demo alert token (`alerts_ingest` scope). Fingerprints are `acme-<scenario>-<rule>-<service>`, so repeats deduplicate and a flapping alert reopens.
- **Demo load** runs Mayday's `load/LoadGen.java` (unchanged) as a child process: virtual users sign in at Keycloak, each with an account that LoadGen creates in the realm, open the lists and read alerts and incidents at random. Defaults: 1,000 users, 60 s ramp, 300 s, reads only, run id `demo` (the same users come back). It refuses to start while Mayday's `make load` benchmark answers on port 18080; the benchmark uses its own containers and is never touched.

### Scenarios

| Id | Path | What happens in Mayday |
|---|---|---|
| `checkout-latency` | Grafana | `AcmeCheckoutLatencyHigh` (SEV2, Checkout) after about 2 min; an incident opens |
| `payment-provider-outage` | both | Sentry `PaymentProviderTimeout` (SEV1, Billing) and CloudWatch `ALB5XX` (SEV2, Checkout) at once, every 30 s; `AcmePaymentErrors` (SEV1) from Grafana |
| `invoice-backlog` | Grafana | `AcmeQueueBacklog` (SEV3, Billing): an alert, no incident |
| `suspicious-logins` | both | SIEM `SuspiciousLoginBurst` (SEV2, Identity); `AcmeLoginFailures` from Grafana |
| `flapping-disk` | direct | `KafkaDiskUsageHigh` (SEV3, SRE) fires, resolves and fires again: one alert reopens |
| `noisy-low-sev` | direct | SEV4 and SEV5 repeats from Datadog: counts go up, no new alerts |
| `alert-storm` | direct | 400 alerts in 60 s; Mayday's own rule `AlertIntakeStorm` then fires on Mayday's intake rate (SEV3, SRE) |

### Control page and API

| Call | Use |
|---|---|
| `GET /` | Control page: scenarios, demo load, shop health, what was sent (links to the alert and incident in Mayday) |
| `GET /api/state` | Scenarios, log, shop health, load state |
| `POST /api/scenarios/<id>/start`, `/stop` | Start or stop a scenario (404 for an unknown id) |
| `POST /api/load/start` | `{"users","rampSeconds","durationSeconds","writes"}`; 409 with the reason when refused |
| `POST /api/load/stop`, `POST /api/stop` | Stop the load; stop all scenarios and the load |
| `GET /metrics` | The shop's metrics |

### Settings

| Variable | Local stack | Use |
|---|---|---|
| `ACME_MAYDAY_URL` | `http://mayday:8080` | Mayday for alerts. Mayday in the IDE: `http://host.docker.internal:8080` |
| `ACME_GATEWAY_URL` | `http://gateway:8080` | The gateway in front of Mayday, for the demo load |
| `ACME_TOKEN_URL`, `ACME_CLIENT_ID`, `ACME_CLIENT_SECRET` | Keycloak token endpoint, `acme-shop`, `acme-shop-secret` | Client credentials for direct alerts. The users of the demo load sign in at the same endpoint |
| `ACME_GRAFANA_URL`, `ACME_GRAFANA_TOKEN` | `http://lgtm:3000`, none (anonymous admin) | Grafana API for the shop's content; empty URL: deploy nothing |
| `ACME_OTLP_ENDPOINT` | `http://lgtm:4318` | Traces |
| `ACME_MAYDAY_METRICS_URL` | `http://mayday:9091/metrics` | Server cost per user in the load output |
| `ACME_BENCHMARK_PROBE` | `http://host.docker.internal:18080/readyz` | A running benchmark blocks demo load |
| `ACME_DATABASE_URL`, `_USER`, `_PASSWORD` | Mayday's PostgreSQL | History |
| `ACME_PORT`, `ACME_MAYDAY_PUBLIC_URL`, `ACME_GRAFANA_PUBLIC_URL`, `ACME_LOADGEN_CLASSPATH` | `8090`, `http://localhost:8080`, `http://localhost:3000`, `/opt/acme-shop/loadgen` | Control page, links, LoadGen classes |

## Run

```bash
make up        # from the repository root: Mayday, the stack and Acme Shop
```

```bash
curl -X POST localhost:8090/api/scenarios/payment-provider-outage/start
```

```bash
curl -X POST localhost:8090/api/stop
```

Tests (needs Docker for PostgreSQL): `./gradlew -p acme-shop test`. Image: `docker build -f acme-shop/Dockerfile -t acme-shop:local .` (repository root as context, for LoadGen).

## Positive use cases

- A sales engineer runs `make up` and shows Mayday with 60 days of Acme Shop history: reports with response times, closed incidents with the alerts that opened them.
- They start "Payment provider outage". Sentry and CloudWatch alerts arrive at once and open incidents; about 2 minutes later Grafana's `AcmePaymentErrors` joins. The alert's link opens the failing request in Tempo, and the "Acme Shop" dashboard shows the errors.
- They start "Flapping disk alert" and show one alert that reopens instead of a stream of new ones.
- They start "Alert storm" and show that Mayday's own Grafana rule tells SRE about the storm: Mayday monitors Mayday.
- They start demo load with 1,000 users and show Mayday's "Mayday performance" dashboard under load.

## Negative use cases

- Mayday is not up: sends fail and the log on the control page shows the HTTP error; the shop's metrics still reach Grafana.
- Mayday runs without demo data (`MAYDAY_DEMO=false`): the teams are missing, the history exits at once with "teams … missing", and Mayday refuses alerts for unknown teams (`invalid`).
- The history is there: `acme-history` writes nothing.
- Grafana is not reachable: the shop retries for 5 minutes and logs the failure; scenarios with the direct path still work.
- A benchmark runs: demo load answers 409.
- Grafana scenarios take about 2 minutes (scrape, rule interval 30 s, `for: 1m`, group wait); direct scenarios are immediate.

## Rebuild checklist

- `src/main/kotlin/acme/shop/`: `Main` (`serve`, `history`), `Shop`, `ShopTraces`, `Intake`, `Scenarios`, `LoadRunner`, `Simulator`, `GrafanaSetup`, `History`; `src/main/resources/acme/index.html`, `dashboard.json`.
- `Dockerfile` (shop, LoadGen), `compose.yaml` (`acme-history`, `acme-shop`), `.github/workflows/acme-shop.yml`.
- Tests: `SimulatorContractTest`, `IntegrationContractTest` (intake, Grafana API), `HistoryContractTest` (Mayday reads the rows), `DemoLoadContractTest` (LoadGen signs in at a real Keycloak and renews its tokens).
