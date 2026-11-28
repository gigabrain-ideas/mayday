# Load test

The load test measures how many concurrent users one Mayday replica serves while the interface stays fast. It is the gate for every performance change.

## Sizing case: a major outage

Mayday is sized for a major outage, not for a calm day. During an outage responders depend on Mayday, so Mayday must not be the bottleneck then.

The outage seed contains:

- 30 days of history: 298,000 resolved alerts, 3,000 closed incidents with 5 timeline notes each (`seed.sql`).
- 2,000 open alerts sent through the public intake. They open incidents and start escalations that page again and again.

`SEED=calm` leaves out the open alerts. Use it only to compare.

## What one virtual user does

`LoadGen.java` copies one signed-in browser tab of the web interface (JDK only, virtual threads):

- Dev login, the first page load (index and hashed assets, 30 % with a cold cache), and the gRPC-Web calls of each page.
- One `EventService.Subscribe` stream for the whole session, with the browser's reconnect rule.
- The stream filter of the open page (event types, or the subject of a detail page), and a new stream when the page changes.
- The list reloads that live events cause, with the same rules as the web interface. When the web interface changes its reload rules, change `LoadGen.java` in the same commit.
- Personas: 70 % idle, 25 % browse (mean think time 30 s), 5 % write (acknowledge, comment, raise alerts).
- Alert intake at 7 alerts each minute (about 10,000 each day). `BURST=1` adds 200 alerts in 10 s in the middle of the hold.

## Run it

```bash
make load                              # 1,000 users, 60 s ramp, 300 s hold
make load USERS=3000 BURST=1           # 3,000 users and an alert burst
STOP=1 load/run.sh                     # remove the containers
```

`run.sh` does this:

1. Starts PostgreSQL (`mayday-load-db`, 4 CPU, 3 GiB).
2. The first time only, makes the template database `mayday_seed_<seed>`.
3. Before each run, makes the `mayday` database again from the template, so each run starts from the same data.
4. Starts the app as one pod-sized container (`CPUS=2`, `MEM=2g`, `POOL=20`), so the app and the generator do not share CPU.
5. Runs the generator on the host and writes the results to `build/load/<time>-u<users>-<seed>/`: generator summary, Docker stats, `/metrics`, the top PostgreSQL statements and the app log.

The run fails (exit 1) when it misses the gate. The default gate is unary read p95 ≤ 50 ms, p99 ≤ 200 ms, and errors ≤ 0.1 %. Set `GATE` to change it.

`BrowserProbe.java` measures what a person sees: time to the first byte, and time until the incident list shows, in headless Chromium. It uses the Playwright jars from the Gradle cache (`make e2e` downloads them):

```bash
java -cp "<playwright jars>" load/BrowserProbe.java --base http://127.0.0.1:18080 --samples 10 --every 30
```

## Limits

- One host has about 16,000 ephemeral ports for each pair of source and target addresses. The generator uses one connection for each user's stream, plus a small shared pool. Above about 12,000 users, give two target addresses (`--base a,b`) or use more hosts.
- Dev login works only on a loopback address. On a shared environment, use API tokens.
- A laptop measures one replica. The claim of 50,000 to 100,000 users needs a cluster test with several generator hosts.

## Negative cases

- Do not compare runs that use a different seed, CPU limit or pool size.
- Do not run the generator and the app on the same CPUs to measure capacity. The generator then takes CPU from the app.
- Do not use the load test as a functional test. Contract tests prove behaviour; the load test proves speed under load.
