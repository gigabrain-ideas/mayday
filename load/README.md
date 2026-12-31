# Load test

The load test checks that one Mayday replica serves **1,000 concurrent users** and stays fast, also during an alert burst. It is the gate for every performance change. More users run on more replicas behind a load balancer; the test proves the capacity of one.

## Sizing case: a major outage

Mayday is sized for a major outage, not for a calm day. During an outage responders depend on Mayday, so Mayday must not be the bottleneck then.

The outage seed contains:

- 30 days of history: 298,000 resolved alerts with their activity, 3,000 closed incidents with 5 timeline notes each (`seed.sql`).
- 2,000 open alerts sent through the public intake. They open incidents and start escalations that page again and again.

`SEED=calm` leaves out the open alerts. Use it only to compare.

## What one virtual user does

`LoadGen.java` copies one signed-in browser tab of the web interface (JDK only, virtual threads):

- Its own HTTP client, so its own connections, like one browser.
- Dev login, the first page load (index and hashed assets, 30 % with a cold cache), and the gRPC-Web calls of each page.
- One `EventService.Subscribe` stream for the whole session, with the browser's reconnect rule.
- Sessions end after an exponential time (mean `SESSION`, 900 s): the person leaves and another signs in, with new connections.
- The stream filter of the open page (event types, or the subject of a detail page), and a new stream when the page changes.
- The list reloads that live events cause, with the same rules as the web interface. When the web interface changes its reload rules, change `LoadGen.java` in the same commit.
- Personas: 70 % idle, 25 % browse (mean think time 30 s), 5 % write (acknowledge, comment, raise alerts).
- Alert intake at 7 alerts each minute (about 10,000 each day), and a burst of `BURST` alerts (200) in 10 s in the middle of the hold: the open seed alerts fire again, as in an outage.

## Run it

```bash
make load                              # 1,000 users, 60 s ramp, 300 s hold, burst of 200 alerts
BURST=0 load/run.sh                    # no burst
STOP=1 load/run.sh                     # remove the containers
```

`run.sh` does this:

1. Starts PostgreSQL (`mayday-load-db`, 4 CPU, 3 GiB).
2. The first time only, makes the template database `mayday_seed_<seed>_<checksum of seed.sql>`. A run that stops before the template is complete leaves none. Old templates stay in the volume `mayday-load-pg`.
3. Before each run, makes the `mayday` database again from the template, so each run starts from the same data.
4. Starts the app as one pod-sized container (`CPUS=2`, `MEM=2g`, `POOL=20`). For the test only, the app runs a GC cycle every 5 s, so its live set is current.
5. Runs the generator in its own container (`GEN_CPUS=4`, `GEN_MEM=4g`) on the same Docker network: no host port proxy between generator and app, and one kernel clock, so event delays are real.
6. Writes the results to `build/load/<time>-u<users>-<seed>/`: generator summary, Docker stats, established sockets on the app, `/metrics`, the top PostgreSQL statements and the app log.

The generator keeps every number per phase: `ramp` (left out), `steady`, `burst` (60 s from the burst) and `recovery`. It reads the server's `/metrics` before the ramp and at the end of steady state and prints the **server cost per user**: live heap, direct buffers, other JVM memory and threads. The live heap from `/metrics` is the ZGC live set and includes objects that died since the last cycle, so it is high. For the exact number run `HISTO=1 APP_IMAGE=gradle:9-jdk25 load/run.sh`: the JDK image has `jcmd`, and the run saves class histograms after a full GC, idle (`histo-idle.txt`) and in steady state (`histo-steady.txt`).

The run fails (exit 1) when it misses the gate. The default gate is steady-state unary read p95 ≤ 50 ms, p99 ≤ 200 ms, and errors ≤ 0.1 % outside the ramp. Set `GATE` to change it.

`BrowserProbe.java` measures what a person sees: time to the first byte, and time until the incident list shows, in headless Chromium. It uses the Playwright jars from the Gradle cache (`make e2e` downloads them):

```bash
java -cp "<playwright jars>" load/BrowserProbe.java --base http://127.0.0.1:18080 --samples 10 --every 30
```

## Limits

- One host has about 16,000 ephemeral ports for each pair of source and target addresses. The generator uses one connection for each user's stream, plus a small shared pool. Above about 12,000 users, give two target addresses (`--base a,b`) or use more hosts.
- Dev login works only on a loopback address. On a shared environment, use API tokens.

## Negative cases

- Do not compare runs that use a different seed, CPU limit or pool size.
- Do not run the generator and the app on the same CPUs to measure capacity. The generator then takes CPU from the app.
- Do not let virtual users share connections (`--shared-connections`) to measure capacity: the server then holds far fewer sockets than with real browsers.
- Do not measure event delay across two clocks (host and container): clock drift shows as delay.
- Do not use the load test as a functional test. Contract tests prove behaviour; the load test proves speed under load.
