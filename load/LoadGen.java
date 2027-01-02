import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.regex.*;

/**
 * JDK-only load generator for Mayday. Each virtual user behaves like one signed-in browser tab of the web interface:
 * sign-in at Keycloak, first page load (index + hashed assets, cold or warm cache), the gRPC-Web calls each page makes, one long-lived
 * EventService.Subscribe stream with the browser's reconnect rule (1 s + random up to 10 s, doubling to 60 s), and the reloads that live events trigger
 * (150 ms + random 0-5000 ms spread, debounced per listener; lists ignore events that change none of their columns). Optional alert intake on POST /api/v1/alerts.
 *
 * java -Xmx2g LoadGen.java --base http://127.0.0.1:8080 --token-url http://127.0.0.1:8081/realms/mayday/protocol/openid-connect/token --users 1000 --ramp 60 --duration 300 --out run.json
 */
public class LoadGen {
    // ---------- configuration ----------
    static String[] bases = {"http://127.0.0.1:8080"};
    static int users = 50, rampSec = 30, durationSec = 120, clientsN = 0;
    static String out = "loadgen-result.json", runId = Long.toString(System.currentTimeMillis() % 1_000_000, 36);
    static double idleFrac = 0.70, browseFrac = 0.25, coldFrac = 0.30, thinkMean = 30, alertsPerMin = 7, writeProb = 0.25;
    static int fingerprints = 2000, intervalSec = 10;
    static boolean react = true, streams = true;
    static double gateP95 = 0, gateP99 = 0, gateErrorPct = -1;
    /** ramp (left out of the statistics), steady, burst (60 s from the burst), recovery. Every histogram and error is kept per phase. */
    static volatile String PHASE = "ramp";
    static int burstN = 0, burstAt = -1, sessionMean = 0;
    static String metricsUrl;
    static boolean browserConnections = true;
    static final Map<String, Map<String, Double>> SERVER = new LinkedHashMap<>();
    static String tokenUrl = "http://127.0.0.1:8081/realms/mayday/protocol/openid-connect/token", keycloakAdmin = "admin:admin";

    static final long T0 = System.nanoTime();
    static volatile boolean stopping;
    /** Counted down when the run ends: every wait of the generator ends at its deadline or at once on stop. */
    static final CountDownLatch STOP = new CountDownLatch(1);
    static HttpClient[] clients;
    static final ExecutorService VT = Executors.newVirtualThreadPerTaskExecutor();
    static final Random SEEDS = new Random(42);
    // Same rules as web/src/lib/hooks.ts: RELOAD_SPREAD, and the first connect of a tab is no resync.
    static final int SPREAD = 5000;
    /** Marks an event that carries the changed row (Event.item). */
    static final String ITEM = "\u0000item";

    // ---------- shared catalog learned from responses (bounded) ----------
    static volatile String[] incidentKeys = new String[0], incidentIds = new String[0], alertIds = new String[0], firingAlertIds = new String[0], teamIds = new String[0], teamAlertLabels = new String[0];
    static volatile String jsPath, cssPath, fontPath, reportsChunk, indexLastModified;

    // ---------- statistics ----------
    static final class Hist {
        static final double BASE = Math.log(1.02);
        final AtomicLongArray b = new AtomicLongArray(1200);
        final LongAdder count = new LongAdder(), sumUs = new LongAdder(), bytes = new LongAdder();
        final AtomicLong max = new AtomicLong();
        void add(long us) {
            int i = us <= 1 ? 0 : Math.min(b.length() - 1, 1 + (int) (Math.log(us) / BASE));
            b.incrementAndGet(i); count.increment(); sumUs.add(us); max.accumulateAndGet(us, Math::max);
        }
        double pct(double p) {
            long n = count.sum(); if (n == 0) return 0;
            long target = (long) Math.ceil(p * n), seen = 0;
            for (int i = 0; i < b.length(); i++) { seen += b.get(i); if (seen >= target) return i == 0 ? 1 : Math.exp((i - 0.5) * BASE); }
            return max.get();
        }
    }
    static final ConcurrentHashMap<String, Hist> HIST = new ConcurrentHashMap<>();
    static final ConcurrentHashMap<String, LongAdder> ERR = new ConcurrentHashMap<>(), CNT = new ConcurrentHashMap<>();
    static final AtomicReference<Hist> INTERVAL = new AtomicReference<>(new Hist());
    static final LongAdder intervalErr = new LongAdder();
    static final AtomicInteger activeUsers = new AtomicInteger(), openStreams = new AtomicInteger(), inflight = new AtomicInteger();
    static final List<Map<String, Object>> series = Collections.synchronizedList(new ArrayList<>());

    static Hist h(String k) { return HIST.computeIfAbsent(PHASE + " " + k, x -> new Hist()); }
    static void count(String k) { CNT.computeIfAbsent(k, x -> new LongAdder()).increment(); }
    static void err(String k) { ERR.computeIfAbsent(PHASE + " " + k, x -> new LongAdder()).increment(); intervalErr.increment(); }
    static long now() { return System.nanoTime(); }
    static long us(long since) { return (System.nanoTime() - since) / 1000; }
    static void record(String ep, long startNs, long bytes) {
        long u = us(startNs); Hist x = h(ep); x.add(u); x.bytes.add(bytes); INTERVAL.get().add(u);
    }

    // ---------- minimal protobuf ----------
    static final class Pb {
        final ByteArrayOutputStream o = new ByteArrayOutputStream(64);
        void varint(long v) { while ((v & ~0x7FL) != 0) { o.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; } o.write((int) v); }
        Pb tag(int f, int wt) { varint(((long) f << 3) | wt); return this; }
        Pb i(int f, long v) { if (v != 0) { tag(f, 0); varint(v); } return this; }
        Pb b(int f, boolean v) { return v ? i(f, 1) : this; }
        Pb s(int f, String v) { if (v != null && !v.isEmpty()) bytes(f, v.getBytes(StandardCharsets.UTF_8)); return this; }
        Pb bytes(int f, byte[] v) { tag(f, 2); varint(v.length); o.writeBytes(v); return this; }
        Pb m(int f, Pb v) { return bytes(f, v.o.toByteArray()); }
        Pb ts(int f, Instant t) { return m(f, new Pb().i(1, t.getEpochSecond()).i(2, t.getNano())); }
        byte[] done() { return o.toByteArray(); }
    }

    /** Visits the fields of one message. Length-delimited values are given as (offset, length) into buf. */
    interface Field { void on(int field, int wt, long v, byte[] buf, int off, int len); }
    static void parse(byte[] buf, int off, int len, Field f) {
        int p = off, end = off + len;
        while (p < end) {
            long key = 0; int shift = 0; int c;
            do { c = buf[p++] & 0xFF; key |= (long) (c & 0x7F) << shift; shift += 7; } while ((c & 0x80) != 0);
            int field = (int) (key >>> 3), wt = (int) (key & 7);
            switch (wt) {
                case 0 -> { long v = 0; shift = 0; do { c = buf[p++] & 0xFF; v |= (long) (c & 0x7F) << shift; shift += 7; } while ((c & 0x80) != 0); f.on(field, 0, v, buf, 0, 0); }
                case 1 -> p += 8;
                case 5 -> p += 4;
                case 2 -> { long l = 0; shift = 0; do { c = buf[p++] & 0xFF; l |= (long) (c & 0x7F) << shift; shift += 7; } while ((c & 0x80) != 0); f.on(field, 2, 0, buf, p, (int) l); p += (int) l; }
                default -> throw new IllegalStateException("wire type " + wt);
            }
        }
    }
    static String str(byte[] b, int off, int len) { return new String(b, off, len, StandardCharsets.UTF_8); }

    // ---------- gRPC-Web ----------
    record Reply(int grpc, byte[] msg) {}
    static final ConcurrentHashMap<String, URI> URIS = new ConcurrentHashMap<>();
    static byte[] frame(byte[] msg) { return ByteBuffer.allocate(5 + msg.length).put((byte) 0).putInt(msg.length).put(msg).array(); }

    /** Unary gRPC-Web call. Latency recorded under the method name; failures counted by HTTP status or grpc-status only. */
    static Reply grpc(User u, String method, byte[] msg, int... expected) {
        URI uri = URIS.computeIfAbsent(u.base + "|" + method, k -> URI.create(u.base + "/mayday.v1." + method));
        HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/grpc-web+proto").header("X-Grpc-Web", "1").header("X-User-Agent", "loadgen")
            .header("Authorization", u.bearer()).POST(HttpRequest.BodyPublishers.ofByteArray(frame(msg))).build();
        long t = now(); inflight.incrementAndGet();
        try {
            HttpResponse<byte[]> r = u.client.send(req, HttpResponse.BodyHandlers.ofByteArray());
            byte[] body = r.body();
            record(method, t, body.length);
            if (r.statusCode() != 200) { err(method + " http=" + r.statusCode()); return new Reply(-r.statusCode(), null); }
            byte[] data = null; int status = r.headers().firstValue("grpc-status").map(Integer::parseInt).orElse(-1);
            int p = 0;
            while (p + 5 <= body.length) {
                int flag = body[p] & 0xFF, len = ByteBuffer.wrap(body, p + 1, 4).getInt();
                if ((flag & 0x80) != 0) status = trailerStatus(body, p + 5, len); else data = Arrays.copyOfRange(body, p + 5, p + 5 + len);
                p += 5 + len;
            }
            if (status != 0) {
                boolean ok = false; for (int e : expected) ok |= e == status;
                if (ok) count(method + " grpc=" + status + " (expected)"); else err(method + " grpc=" + status);
            }
            return new Reply(status, data);
        } catch (Exception e) {
            record(method, t, 0); err(method + " exc=" + e.getClass().getSimpleName());
            return new Reply(-1, null);
        } finally { inflight.decrementAndGet(); }
    }
    static int trailerStatus(byte[] b, int off, int len) {
        for (String line : str(b, off, len).split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("grpc-status")) return Integer.parseInt(line.substring(c + 1).trim());
        }
        return -2;
    }

    static int http(User u, String ep, HttpRequest.Builder b, boolean drain) {
        long t = now(); inflight.incrementAndGet();
        try {
            HttpResponse<InputStream> r = u.client.send(b.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofInputStream());
            long n; try (InputStream in = r.body()) { n = drain ? in.transferTo(OutputStream.nullOutputStream()) : in.transferTo(OutputStream.nullOutputStream()); }
            record(ep, t, n);
            if (r.statusCode() >= 400) err(ep + " http=" + r.statusCode());
            else count(ep + " http=" + r.statusCode());
            return r.statusCode();
        } catch (Exception e) {
            record(ep, t, 0); err(ep + " exc=" + e.getClass().getSimpleName()); return -1;
        } finally { inflight.decrementAndGet(); }
    }

    // ---------- requests (field numbers from proto/mayday/v1) ----------
    static final byte[] EMPTY = new byte[0];
    static byte[] listIncidents() { return new Pb().b(1, true).i(9, 50).done(); }
    static byte[] listAlerts() { Pb p = new Pb(); p.i(1, 1); p.i(1, 2); return p.i(8, 100).done(); }
    static byte[] countFiring() { return new Pb().i(1, 1).done(); }
    static byte[] ref(String r) { return new Pb().s(1, r).done(); }
    static byte[] id(String id) { return new Pb().s(1, id).done(); }
    static byte[] users(Collection<String> ids) { Pb p = new Pb(); ids.forEach(i -> p.s(4, i)); return p.done(); }
    static byte[] runs(int kind, String ref) { return new Pb().i(1, kind).s(2, ref).done(); }
    static byte[] report() { Instant to = Instant.now(); return new Pb().ts(3, to.minus(Duration.ofDays(30))).ts(4, to).done(); }

    // ---------- response parsing into the shared catalog ----------
    static void learnIncidents(byte[] page, Set<String> commanders) {
        if (page == null) return;
        List<String> keys = new ArrayList<>(), ids = new ArrayList<>();
        parse(page, 0, page.length, (f, wt, v, b, o, l) -> {
            if (f != 1 || wt != 2) return;
            String[] kv = new String[2];
            parse(b, o, l, (f2, wt2, v2, b2, o2, l2) -> {
                if (f2 == 1) kv[0] = str(b2, o2, l2); else if (f2 == 3) kv[1] = str(b2, o2, l2); else if (f2 == 9 && commanders != null) commanders.add(str(b2, o2, l2));
            });
            if (kv[0] != null) { ids.add(kv[0]); keys.add(kv[1]); }
        });
        if (!keys.isEmpty()) { incidentKeys = keys.toArray(String[]::new); incidentIds = ids.toArray(String[]::new); }
    }
    static void learnAlerts(byte[] page) {
        if (page == null) return;
        List<String> all = new ArrayList<>(), firing = new ArrayList<>();
        parse(page, 0, page.length, (f, wt, v, b, o, l) -> {
            if (f != 1 || wt != 2) return;
            String[] id = new String[1]; long[] st = new long[1];
            parse(b, o, l, (f2, wt2, v2, b2, o2, l2) -> { if (f2 == 1) id[0] = str(b2, o2, l2); else if (f2 == 7) st[0] = v2; });
            if (id[0] != null) { all.add(id[0]); if (st[0] == 1) firing.add(id[0]); }
        });
        if (!all.isEmpty()) alertIds = all.toArray(String[]::new);
        firingAlertIds = firing.toArray(String[]::new);
    }
    static void learnTeams(byte[] teams) {
        if (teams == null) return;
        List<String> ids = new ArrayList<>(), alertLabels = new ArrayList<>();
        parse(teams, 0, teams.length, (f, wt, v, b, o, l) -> {
            if (f != 1 || wt != 2) return;
            parse(b, o, l, (f2, wt2, v2, b2, o2, l2) -> { if (f2 == 1) ids.add(str(b2, o2, l2)); else if (f2 == 2) alertLabels.add(str(b2, o2, l2)); });
        });
        if (!ids.isEmpty()) { teamIds = ids.toArray(String[]::new); teamAlertLabels = alertLabels.toArray(String[]::new); }
    }
    /** Returns {alertIds..} of an Incident or the incident_id / policy_id field of an Alert / Escalation. */
    static List<String> strings(byte[] msg, int field) {
        List<String> r = new ArrayList<>();
        if (msg != null) parse(msg, 0, msg.length, (f, wt, v, b, o, l) -> { if (f == field && wt == 2) r.add(str(b, o, l)); });
        return r;
    }
    static <T> T pick(T[] a, Random r) { return a.length == 0 ? null : a[r.nextInt(a.length)]; }

    // ---------- the virtual user ----------
    enum Persona { IDLE, BROWSE, WRITE }
    enum L { ME, COUNT, MAIN, ESC, RUNS }

    static final class User {
        final int n; final Random rnd; final Persona persona; final String base; volatile HttpClient client;
        /** Each session (sign-in to sign-out) has its own number; a stream of an old session stops. */
        final AtomicInteger session = new AtomicInteger();
        String accessToken, refreshToken;
        /** The access token ends at expiresAt; from renewAt on, the next call renews it (System.nanoTime). */
        volatile long renewAt, expiresAt;
        volatile String page = "none", subject = "", subjectId = "";
        final AtomicInteger gen = new AtomicInteger();
        final AtomicBoolean[] pending = new AtomicBoolean[L.values().length];
        final Set<String> knownUsers = ConcurrentHashMap.newKeySet();
        volatile InputStream stream;
        boolean reportsChunkLoaded;
        boolean everConnected;
        volatile boolean swapped;
        volatile String streamKey = "";

        User(int n) {
            this.n = n; rnd = new Random(SEEDS.nextLong() ^ n);
            double x = rnd.nextDouble();
            persona = x < idleFrac ? Persona.IDLE : x < idleFrac + browseFrac ? Persona.BROWSE : Persona.WRITE;
            base = bases[n % bases.length]; client = browserConnections ? newClient() : clients[n % clients.length];
            for (int i = 0; i < pending.length; i++) pending[i] = new AtomicBoolean();
        }

        void run() {
            activeUsers.incrementAndGet();
            try {
                if (!login()) return;
                firstLoad();
                if (streams) { int sid = session.get(); VT.submit(() -> streamLoop(sid)); }
                long sessionEnd = sessionMean <= 0 ? Long.MAX_VALUE : System.currentTimeMillis() + (long) (-sessionMean * 1000L * Math.log(1 - rnd.nextDouble()));
                while (!stopping) {
                    if (System.currentTimeMillis() > sessionEnd) {
                        // The person closes the browser and another one opens Mayday: new connections, sign-in, first load, stream.
                        count("session.ends");
                        int sid = session.incrementAndGet();
                        try { if (stream != null) stream.close(); } catch (IOException ignored) {}
                        if (browserConnections) { HttpClient old = client; client = newClient(); old.shutdownNow(); }
                        everConnected = false; page = "none";
                        if (!login()) return;
                        firstLoad();
                        if (streams) VT.submit(() -> streamLoop(sid));
                        sessionEnd = System.currentTimeMillis() + (long) (-sessionMean * 1000L * Math.log(1 - rnd.nextDouble()));
                    }
                    double mean = persona == Persona.IDLE ? thinkMean * 20 : persona == Persona.WRITE ? thinkMean * 1.5 : thinkMean;
                    long think = (long) Math.min(mean * 5, Math.max(2, -mean * Math.log(1 - rnd.nextDouble())));
                    sleepUntilStop(think * 1000);
                    if (stopping) break;
                    navigate(nextPage());
                    if (persona == Persona.WRITE && rnd.nextDouble() < writeProb * 2) write();
                }
            } finally { activeUsers.decrementAndGet(); }
        }

        /** The password grant: the person signs in. The browser gets the same tokens from the sign-in page. */
        synchronized boolean login() {
            return token("auth.signIn", "grant_type", "password", "username", username(n), "password", PASSWORD, "scope", "openid");
        }

        /** The Authorization header. The first call in the last minute of the token renews it, like the web interface, and the others wait. */
        String bearer() {
            if (now() - renewAt >= 0) synchronized (this) {
                if (now() - renewAt >= 0 && !token("auth.renew", "grant_type", "refresh_token", "refresh_token", refreshToken)) login();
            }
            return "Bearer " + accessToken;
        }

        private boolean token(String ep, String... form) {
            long t = now();
            try {
                HttpResponse<String> r = client.send(formPost(tokenUrl, "client_id", "mayday-load", form), HttpResponse.BodyHandlers.ofString());
                record(ep, t, r.body().length());
                if (r.statusCode() != 200) { err(ep + " http=" + r.statusCode()); return false; }
                long seconds = Long.parseLong(json(r.body(), "expires_in"));
                accessToken = json(r.body(), "access_token"); refreshToken = json(r.body(), "refresh_token");
                expiresAt = t + seconds * 1_000_000_000L;
                renewAt = expiresAt - Math.min(60, seconds / 2) * 1_000_000_000L;
                return true;
            } catch (Exception e) { record(ep, t, 0); err(ep + " exc=" + e.getClass().getSimpleName()); return false; }
        }

        /** Index, assets (cold) or a revalidation (warm), then what main.tsx, SessionProvider, Layout and the first page ask. */
        void firstLoad() {
            long t = now();
            boolean cold = rnd.nextDouble() < coldFrac;
            String first = persona == Persona.IDLE && rnd.nextDouble() < 0.4 ? "alerts" : "incidents";
            HttpRequest.Builder idx = get("/" + first);
            if (!cold && indexLastModified != null) idx.header("If-Modified-Since", indexLastModified);
            http(this, cold ? "static.index.cold" : "static.index.warm", idx, true);
            if (cold) {
                List<Future<?>> f = new ArrayList<>();
                if (jsPath != null) f.add(VT.submit(() -> http(this, "static.js", get(jsPath).header("Accept-Encoding", "gzip, deflate, br"), true)));
                if (cssPath != null) f.add(VT.submit(() -> http(this, "static.css", get(cssPath).header("Accept-Encoding", "gzip, deflate, br"), true)));
                join(f);
                if (fontPath != null) VT.submit(() -> http(this, "static.font", get(fontPath), true));
                VT.submit(() -> http(this, "static.favicon", get("/favicon.svg"), true));
            }
            long me = now();
            grpc(this, "AuthService/GetMe", EMPTY);
            record("page.me", me, 0);
            List<Future<?>> f = new ArrayList<>();
            f.add(VT.submit(() -> learnTeams(grpc(this, "DirectoryService/ListTeams", EMPTY).msg())));
            f.add(VT.submit(() -> grpc(this, "DirectoryService/ListProjects", EMPTY)));
            f.add(VT.submit(() -> grpc(this, "AlertService/CountAlerts", countFiring())));
            f.add(VT.submit(() -> navigate(first)));
            join(f);
            record(cold ? "page.firstLoad.cold" : "page.firstLoad.warm", t, 0);
        }

        HttpRequest.Builder get(String path) { return HttpRequest.newBuilder(URI.create(base + path)).GET(); }

        String nextPage() {
            if (persona == Persona.IDLE) return rnd.nextDouble() < 0.5 ? (rnd.nextBoolean() ? "incidents" : "alerts") : (rnd.nextBoolean() ? "incident" : "alert");
            double x = rnd.nextDouble();
            return x < 0.28 ? "incidents" : x < 0.58 ? "incident" : x < 0.76 ? "alerts" : x < 0.92 ? "alert" : x < 0.97 ? "oncall" : "reports";
        }

        void navigate(String to) {
            gen.incrementAndGet();
            for (AtomicBoolean p : pending) p.set(false);
            switch (to) {
                case "incident" -> { int i = incidentKeys.length == 0 ? -1 : rnd.nextInt(incidentKeys.length); if (i < 0) { to = "incidents"; } else { subject = incidentKeys[i]; subjectId = incidentIds[i]; } }
                case "alert" -> { String a = pick(alertIds, rnd); if (a == null) to = "alerts"; else { subject = a; subjectId = a; } }
                default -> {}
            }
            page = to;
            if (streams && !streamFilter().equals(streamKey) && stream != null) {
                swapped = true;
                try { stream.close(); } catch (IOException ignored) {}
            }
            long t = now();
            load(L.MAIN);
            if (to.equals("alert")) { load(L.ESC); load(L.RUNS); }
            record("page." + to, t, 0);
        }

        /** What one listener reloads; the same calls as the first render of the page. */
        void load(L l) {
            String p = page, s = subject;
            switch (l) {
                case ME -> grpc(this, "AuthService/GetMe", EMPTY);
                case COUNT -> grpc(this, "AlertService/CountAlerts", countFiring());
                case MAIN -> {
                    switch (p) {
                        case "incidents" -> {
                            Set<String> cmd = new HashSet<>();
                            learnIncidents(grpc(this, "IncidentService/ListIncidents", listIncidents()).msg(), cmd);
                            people(cmd);
                        }
                        case "incident" -> {
                            Future<Reply> tl = VT.submit(() -> grpc(this, "IncidentService/ListTimeline", ref(s)));
                            Reply inc = grpc(this, "IncidentService/GetIncident", ref(s));
                            List<String> linked = strings(inc.msg(), 21);
                            if (linked.size() > 20) linked = linked.subList(0, 20);
                            Semaphore six = new Semaphore(6);
                            List<Future<?>> f = new ArrayList<>();
                            for (String a : linked) f.add(VT.submit(() -> { six.acquireUninterruptibly(); try { grpc(this, "AlertService/GetAlert", id(a)); } finally { six.release(); } }));
                            join(f); join(List.of(tl));
                        }
                        case "alerts" -> learnAlerts(grpc(this, "AlertService/ListAlerts", listAlerts()).msg());
                        case "alert" -> {
                            Reply a = grpc(this, "AlertService/GetAlert", id(s), 5);
                            List<String> inc = strings(a.msg(), 11);
                            if (!inc.isEmpty()) grpc(this, "IncidentService/GetIncident", ref(inc.get(0)));
                        }
                        case "oncall" -> grpc(this, "OnCallService/GetOnCall", EMPTY);
                        case "reports" -> {
                            if (!reportsChunkLoaded && reportsChunk != null && rnd.nextDouble() < coldFrac) http(this, "static.reportsChunk", get(reportsChunk).header("Accept-Encoding", "gzip, deflate, br"), true);
                            reportsChunkLoaded = true;
                            grpc(this, "ReportService/GetReport", report());
                        }
                        default -> {}
                    }
                }
                case ESC -> {
                    if (!p.equals("alert")) return;
                    List<String> pol = strings(grpc(this, "EscalationService/GetEscalation", id(s), 5).msg(), 3);
                    if (!pol.isEmpty()) grpc(this, "EscalationService/GetPolicy", id(pol.get(0)), 5);
                }
                case RUNS -> { if (p.equals("alert")) grpc(this, "AgentRunService/ListRuns", runs(2, s)); }
            }
        }

        void people(Set<String> ids) {
            ids.removeAll(knownUsers);
            if (ids.isEmpty()) return;
            grpc(this, "UserService/ListUsers", users(ids));
            knownUsers.addAll(ids);
        }

        void write() {
            switch (page) {
                case "alert" -> {
                    String a = pick(firingAlertIds, rnd);
                    if (a != null && rnd.nextBoolean()) grpc(this, "AlertService/AcknowledgeAlert", id(a), 9, 7);
                    else grpc(this, "AlertService/AddAlertUpdate", new Pb().s(1, subject).s(2, "load test note " + n).done(), 9, 7);
                }
                case "incident" -> grpc(this, "IncidentService/AddTimelineEntry", new Pb().s(1, subject).s(2, "load test update " + n).done(), 9, 7);
                case "incidents" -> {
                    if (rnd.nextDouble() < 0.05 && teamIds.length > 0)
                        grpc(this, "IncidentService/DeclareIncident", new Pb().s(1, "Load test incident " + n).i(3, 3).s(4, pick(teamIds, rnd)).done(), 9, 7);
                }
                default -> {}
            }
        }

        // ----- live events: hooks.ts ensureLive + useLive -----
        /** The filter of hooks.ts: the union of the mounted listeners (Layout, session, and the open page). */
        String streamFilter() {
            return switch (page) {
                case "incidents" -> "t:incident.created,t:incident.updated";
                case "oncall" -> "t:oncall.changed";
                case "incident", "alert" -> "s:" + subjectId;
                default -> "";
            };
        }

        static byte[] subscribeRequest(String filter) {
            Pb p = new Pb().s(1, "agent.changed").s(1, "alert.created").s(1, "alert.updated");
            for (String part : filter.split(",")) {
                if (part.startsWith("t:")) p.s(1, part.substring(2));
                else if (part.startsWith("s:")) p.s(2, part.substring(2));
            }
            return p.done();
        }

        void streamLoop(int sid) {
            int attempt = 0;
            while (!stopping && session.get() == sid) {
                String filter = streamFilter(); streamKey = filter;
                // One immediate connect for each page change and each renewed token. When it fails, the normal wait applies.
                boolean afterSwap = swapped; swapped = false;
                HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/mayday.v1.EventService/Subscribe"))
                    .header("Content-Type", "application/grpc-web+proto").header("X-Grpc-Web", "1").header("Authorization", bearer())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(frame(subscribeRequest(filter)))).build();
                long t = now(), tokenEnd = expiresAt, renewal = renewAt; boolean open = false;
                try {
                    HttpResponse<InputStream> r = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                    record("stream.connect", t, 0);
                    stream = r.body();
                    if (r.statusCode() != 200) { err("stream http=" + r.statusCode()); r.body().close(); }
                    else {
                        openStreams.incrementAndGet(); open = true;
                        DataInputStream in = new DataInputStream(new BufferedInputStream(r.body(), 4096));
                        boolean connected = false;
                        while (!stopping) {
                            int flag = in.read();
                            if (flag < 0) { if (!stopping && !swapped && session.get() == sid) err("stream eof-without-trailer"); break; }
                            int len = in.readInt();
                            byte[] msg = in.readNBytes(len);
                            if ((flag & 0x80) != 0) { streamEnded(trailerStatus(msg, 0, len), tokenEnd); break; }
                            String[] ev = new String[2]; long[] at = new long[2]; Map<String, String> data = new HashMap<>(2);
                            parse(msg, 0, len, (f, wt, v, b, o, l) -> {
                                if (f == 1) ev[0] = str(b, o, l);
                                else if (f == 2) ev[1] = str(b, o, l);
                                else if (f == 3) parse(b, o, l, (f2, w2, v2, b2, o2, l2) -> { if (f2 == 1) at[0] = v2; else if (f2 == 2) at[1] = v2; });
                                else if (f == 5) { String[] kv = new String[2]; parse(b, o, l, (f2, w2, v2, b2, o2, l2) -> kv[f2 - 1] = str(b2, o2, l2)); if (kv[0] != null) data.put(kv[0], kv[1]); }
                                else if (f == 6) data.put(ITEM, "1");
                            });
                            long lagUs = (Instant.now().toEpochMilli() * 1000) - (at[0] * 1_000_000 + at[1] / 1000);
                            if ("ping".equals(ev[0])) {
                                count("events.ping");
                                if (!connected) { record("stream.firstPing", t, 0); connected = true; if (everConnected && !afterSwap) onEvent("live.connected", "", data); everConnected = true; swapped = false; }
                            } else {
                                count("events.received"); count("event " + ev[0]);
                                h("event.deliveryLag").add(Math.max(1, lagUs));
                                onEvent(ev[0], ev[1] == null ? "" : ev[1], data);
                            }
                            // The browser changes to a stream with the renewed token. The next ping (every 25 s) is early enough for that. After a failed renewal it keeps its stream.
                            if (renewal - t > 0 && now() - renewal >= 0) { swapped = true; break; }
                        }
                    }
                } catch (Exception e) {
                    if (!stopping && !swapped && session.get() == sid) { if (!open) record("stream.connect", t, 0); else record("stream.lifetime", t, 0); err("stream exc=" + e.getClass().getSimpleName()); }
                } finally {
                    if (open) openStreams.decrementAndGet();
                    try { if (stream != null) stream.close(); } catch (IOException ignored) {}
                }
                if (stopping || session.get() != sid) break;
                // A page change or a renewed token: the browser opens the new stream at once and loses no event.
                if (swapped) { count("stream.swaps"); continue; }
                count("stream.reconnects");
                onEvent("live.disconnected", "", Map.of());
                // Same rule as reconnectDelay in web/src/lib/live.ts.
                if ((now() - t) / 1_000_000 > 60_000) attempt = 0;
                sleepUntilStop(1000 + (long) (rnd.nextDouble() * Math.min(60_000, 10_000L << Math.min(attempt++, 3))));
                // A page change in the wait is no swap: events were lost, so the pages reload.
                swapped = false;
            }
        }

        /** Mayday ends a stream with UNAUTHENTICATED (16) when its access token expires: that is no error. The next stream has the renewed token. */
        void streamEnded(int status, long tokenEnd) {
            // The expiry in the token has whole seconds, so it can be up to 1 s earlier.
            if (status == 16 && now() - tokenEnd >= -1_000_000_000L) count("stream.token-expired"); else if (!stopping) err("stream grpc=" + status);
        }

        void onEvent(String t, String sid, Map<String, String> d) {
            if (!react) return;
            boolean resync = t.equals("live.connected") || t.equals("events.resync");
            String p = page;
            if (resync || t.equals("agent.changed")) schedule(L.ME, SPREAD);
            if (resync) schedule(L.COUNT, SPREAD);
            else if (t.startsWith("alert.") && !d.containsKey("firing")) { /* Layout ignores it */ }
            switch (p) {
                // Lists patch themselves from an event that carries the row (web/src/lib/patch.ts); they reload only without it.
                case "incidents" -> { if (resync || (t.startsWith("incident.") && !t.equals("incident.timeline") && !d.containsKey(ITEM))) schedule(L.MAIN, SPREAD); else if (d.containsKey(ITEM)) count("patch incidents"); }
                case "incident" -> { if (resync || (t.startsWith("incident.") && sid.equals(subjectId))) schedule(L.MAIN, resync ? SPREAD : 0); }
                case "alerts" -> { if (resync || ((t.equals("alert.created") || t.equals("alert.updated")) && !d.containsKey(ITEM))) schedule(L.MAIN, SPREAD); else if (d.containsKey(ITEM)) count("patch alerts"); }
                case "alert" -> {
                    if (resync || (t.equals("alert.updated") && sid.equals(subjectId))) schedule(L.MAIN, resync ? SPREAD : 0);
                    if (resync || (t.startsWith("alert.") && sid.equals(subjectId))) schedule(L.ESC, resync ? SPREAD : 0);
                    if (resync || (t.equals("agent_run.updated") && subjectId.equals(d.get("subjectId")))) schedule(L.RUNS, resync ? SPREAD : 0);
                }
                case "oncall" -> { if (resync || t.equals("oncall.changed")) schedule(L.MAIN, SPREAD); }
                default -> {}
            }
        }

        void schedule(L l, int spread) {
            if (!pending[l.ordinal()].compareAndSet(false, true)) return;
            int g = gen.get();
            long delay = 150 + (spread == 0 ? 0 : rnd.nextInt(spread));
            VT.submit(() -> {
                sleepUntilStop(delay);
                pending[l.ordinal()].set(false);
                if (stopping || (l != L.ME && l != L.COUNT && g != gen.get())) return;
                count("reload " + l + (l == L.MAIN || l == L.ESC || l == L.RUNS ? " " + page : ""));
                load(l);
            });
        }
    }

    // ---------- alert intake (monitoring tools) ----------
    static void intake() {
        if (alertsPerMin <= 0) return;
        User u = new User(0);
        if (!u.login()) return;
        Random r = new Random(7);
        String[] sev = {"SEV1", "SEV2", "SEV3", "SEV3", "SEV3", "SEV4", "SEV4", "SEV4", "SEV4", "SEV5"};
        while (!stopping) {
            sleepUntilStop((long) (-60_000 / alertsPerMin * Math.log(1 - r.nextDouble())));
            if (stopping) break;
            String team = teamAlertLabels.length == 0 ? "sre" : pick(teamAlertLabels, r);
            int fp = r.nextInt(fingerprints);
            boolean resolve = r.nextDouble() < 0.35;
            String json = "{\"title\":\"Load alert " + fp + "\",\"team\":\"" + team + "\",\"severity\":\"" + sev[r.nextInt(sev.length)] + "\",\"source\":\"loadgen\",\"fingerprint\":\"lg-" + runId + "-" + fp + "\""
                + (resolve ? ",\"status\":\"RESOLVED\"" : "") + "}";
            VT.submit(() -> http(u, resolve ? "intake.alert.resolve" : "intake.alert.fire", HttpRequest.newBuilder(URI.create(u.base + "/api/v1/alerts"))
                .header("Content-Type", "application/json").header("X-Requested-With", "mayday").header("Authorization", u.bearer())
                .POST(HttpRequest.BodyPublishers.ofString(json)), true));
        }
    }

    // ---------- accounts and tokens (Keycloak) ----------
    static final String PASSWORD = "load-test-password";
    static String username(int n) { return "lg-" + runId + "-" + n; }

    /**
     * Creates the account of each virtual user in the realm. The id comes from the name: Mayday knows a person by it, so a new Keycloak
     * next to an old database gives the same people. Accounts of an earlier run with the same run id stay as they are.
     */
    static void createAccounts() throws Exception {
        long t = now();
        int realm = tokenUrl.indexOf("/realms/");
        String keycloak = tokenUrl.substring(0, realm), name = tokenUrl.substring(realm + 8, tokenUrl.indexOf('/', realm + 8));
        String[] admin = keycloakAdmin.split(":", 2);
        for (int from = 0; from < Math.max(1, users); from += 500) {
            StringJoiner list = new StringJoiner(",", "{\"ifResourceExists\":\"SKIP\",\"users\":[", "]}");
            for (int i = from; i < Math.min(from + 500, Math.max(1, users)); i++)
                list.add("{\"id\":\"%4$s\",\"username\":\"%1$s\",\"email\":\"%1$s@load.test\",\"emailVerified\":true,\"enabled\":true,\"firstName\":\"Load\",\"lastName\":\"%2$d\",\"groups\":[\"/staff\"],\"credentials\":[{\"type\":\"password\",\"value\":\"%3$s\"}]}"
                    .formatted(username(i), i, PASSWORD, UUID.nameUUIDFromBytes(username(i).getBytes(StandardCharsets.UTF_8))));
            // The administrator token lives for one minute, so each part gets a new one.
            String token = json(send(formPost(keycloak + "/realms/master/protocol/openid-connect/token", "client_id", "admin-cli",
                "grant_type", "password", "username", admin[0], "password", admin[1])), "access_token");
            send(HttpRequest.newBuilder(URI.create(keycloak + "/admin/realms/" + name + "/partialImport")).timeout(Duration.ofMinutes(5))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(list.toString())).build());
        }
        System.out.printf("accounts: %d in %.1f s%n", users, us(t) / 1e6);
    }
    static String send(HttpRequest request) throws Exception {
        HttpResponse<String> r = clients[0].send(request, HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IOException(request.uri() + " answered " + r.statusCode() + " " + r.body());
        return r.body();
    }
    static HttpRequest formPost(String url, String key, String value, String... form) {
        StringBuilder b = new StringBuilder(key).append('=').append(value);
        for (int i = 0; i < form.length; i += 2) b.append('&').append(form[i]).append('=').append(URLEncoder.encode(form[i + 1], StandardCharsets.UTF_8));
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(b.toString())).build();
    }
    /** One value of a flat token answer: a number, or a string with no escapes. */
    static String json(String body, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":\"?([^\",}]+)").matcher(body);
        if (!m.find()) throw new IllegalStateException("The answer has no " + key);
        return m.group(1);
    }

    // ---------- helpers ----------
    static void sleepUntilStop(long ms) {
        try { STOP.await(ms, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    static void waitUntil(long deadlineMillis) { sleepUntilStop(deadlineMillis - System.currentTimeMillis()); }
    static void join(List<? extends Future<?>> fs) { for (Future<?> f : fs) try { f.get(); } catch (Exception ignored) {} }

    static void discoverAssets() throws Exception {
        HttpClient c = clients[0];
        HttpResponse<String> idx = c.send(HttpRequest.newBuilder(URI.create(bases[0] + "/")).build(), HttpResponse.BodyHandlers.ofString());
        indexLastModified = idx.headers().firstValue("last-modified").orElse(null);
        Matcher m = Pattern.compile("/assets/[^\"]+\\.(js|css)").matcher(idx.body());
        while (m.find()) { if (m.group(1).equals("js")) jsPath = m.group(); else cssPath = m.group(); }
        if (jsPath != null) {
            String js = c.send(HttpRequest.newBuilder(URI.create(bases[0] + jsPath)).build(), HttpResponse.BodyHandlers.ofString()).body();
            Matcher r = Pattern.compile("ReportsPage-[A-Za-z0-9_-]+\\.js").matcher(js);
            if (r.find()) reportsChunk = "/assets/" + r.group();
        }
        if (cssPath != null) {
            String css = c.send(HttpRequest.newBuilder(URI.create(bases[0] + cssPath)).build(), HttpResponse.BodyHandlers.ofString()).body();
            Matcher f = Pattern.compile("/assets/[A-Za-z0-9-]*-latin-wght-normal-[A-Za-z0-9_-]+\\.woff2").matcher(css);
            if (f.find()) fontPath = f.group();
        }
        System.out.printf("assets: js=%s css=%s font=%s reports=%s%n", jsPath, cssPath, fontPath, reportsChunk);
    }

    static void ticker() {
        long last = now(); long lastCount = 0;
        while (!stopping) {
            sleepUntilStop(intervalSec * 1000L);
            Hist iv = INTERVAL.getAndSet(new Hist());
            long errs = intervalErr.sumThenReset();
            double secs = (now() - last) / 1e9; last = now();
            long n = iv.count.sum();
            Runtime rt = Runtime.getRuntime();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("t", Math.round((now() - T0) / 1e9)); row.put("users", activeUsers.get()); row.put("streams", openStreams.get());
            row.put("inflight", inflight.get()); row.put("rps", Math.round(n / secs)); row.put("errors", errs);
            row.put("p50ms", r1(iv.pct(.5) / 1000)); row.put("p95ms", r1(iv.pct(.95) / 1000)); row.put("p99ms", r1(iv.pct(.99) / 1000)); row.put("maxms", r1(iv.max.get() / 1000.0));
            row.put("heapMB", (rt.totalMemory() - rt.freeMemory()) >> 20);
            series.add(row);
            System.out.printf("t=%4ds users=%5d streams=%5d inflight=%4d rps=%6d err=%5d p50=%7.1fms p95=%7.1fms p99=%7.1fms max=%8.1fms heap=%dMB%n",
                row.get("t"), activeUsers.get(), openStreams.get(), inflight.get(), Math.round(n / secs), errs, iv.pct(.5) / 1000, iv.pct(.95) / 1000, iv.pct(.99) / 1000, iv.max.get() / 1000.0, row.get("heapMB"));
        }
    }
    static double r1(double v) { return Math.round(v * 10) / 10.0; }

    static void report(double elapsed) throws IOException {
        StringBuilder j = new StringBuilder("{\n");
        j.append("  \"config\": {\"bases\": \"").append(String.join(",", bases)).append("\", \"users\": ").append(users).append(", \"rampSec\": ").append(rampSec)
            .append(", \"durationSec\": ").append(durationSec).append(", \"idleFrac\": ").append(idleFrac).append(", \"browseFrac\": ").append(browseFrac)
            .append(", \"coldFrac\": ").append(coldFrac).append(", \"thinkMeanSec\": ").append(thinkMean).append(", \"alertsPerMin\": ").append(alertsPerMin)
            .append(", \"clients\": ").append(clients.length).append(", \"runId\": \"").append(runId).append("\"},\n");
        j.append("  \"elapsedSec\": ").append(r1(elapsed)).append(",\n  \"endpoints\": {\n");
        List<String> keys = new ArrayList<>(HIST.keySet()); Collections.sort(keys);
        System.out.printf("%n%-42s %8s %7s %8s %8s %8s %8s %9s %7s%n", "endpoint", "count", "rps", "p50 ms", "p95 ms", "p99 ms", "max ms", "avg bytes", "errors");
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i); Hist x = HIST.get(k); long n = x.count.sum();
            long e = ERR.entrySet().stream().filter(en -> en.getKey().startsWith(k + " ")).mapToLong(en -> en.getValue().sum()).sum();
            j.append(String.format(Locale.ROOT, "    \"%s\": {\"count\": %d, \"rps\": %.2f, \"p50ms\": %.2f, \"p95ms\": %.2f, \"p99ms\": %.2f, \"maxms\": %.2f, \"meanms\": %.2f, \"avgBytes\": %d, \"errors\": %d}%s%n",
                k, n, n / elapsed, x.pct(.5) / 1000, x.pct(.95) / 1000, x.pct(.99) / 1000, x.max.get() / 1000.0, n == 0 ? 0 : x.sumUs.sum() / 1000.0 / n, n == 0 ? 0 : x.bytes.sum() / n, e, i < keys.size() - 1 ? "," : ""));
            System.out.printf(Locale.ROOT, "%-42s %8d %7.1f %8.1f %8.1f %8.1f %8.1f %9d %7d%n", k, n, n / elapsed, x.pct(.5) / 1000, x.pct(.95) / 1000, x.pct(.99) / 1000, x.max.get() / 1000.0, n == 0 ? 0 : x.bytes.sum() / n, e);
        }
        j.append("  },\n  \"server\": {");
        int si = 0;
        for (var e : SERVER.entrySet()) {
            j.append(si++ == 0 ? "\n    " : ",\n    ").append('"').append(e.getKey()).append("\": {");
            int mi = 0; for (var m : e.getValue().entrySet()) j.append(mi++ == 0 ? "" : ", ").append('"').append(m.getKey()).append("\": ").append(m.getValue().longValue());
            j.append('}');
        }
        if (SERVER.containsKey("idle") && SERVER.containsKey("steady")) {
            Map<String, Double> a0 = SERVER.get("idle"), b = SERVER.get("steady"); double u = Math.max(1, b.getOrDefault("users", 1.0));
            System.out.printf("%nserver cost per user (steady vs idle, %d users):%n", (long) u);
            j.append(",\n    \"perUser\": {");
            int pi = 0;
            for (String k : List.of("jvm_gc_live_data_size_bytes", "heap_used_bytes", "direct_buffer_bytes", "nonheap_used_bytes", "jvm_threads_live_threads")) {
                double d = (b.getOrDefault(k, 0.0) - a0.getOrDefault(k, 0.0)) / u;
                System.out.printf("  %-30s %12.1f%n", k, d);
                j.append(pi++ == 0 ? "" : ", ").append('"').append(k).append("\": ").append(String.format(Locale.ROOT, "%.1f", d));
            }
            j.append('}');
        }
        j.append("\n  },\n  \"errors\": {");
        appendMap(j, ERR); j.append("},\n  \"counters\": {"); appendMap(j, CNT); j.append("},\n  \"series\": [\n");
        synchronized (series) {
            for (int i = 0; i < series.size(); i++) {
                StringBuilder row = new StringBuilder("    {");
                series.get(i).forEach((k, v) -> row.append('"').append(k).append("\": ").append(v).append(", "));
                row.setLength(row.length() - 2); j.append(row).append(i < series.size() - 1 ? "},\n" : "}\n");
            }
        }
        j.append("  ]\n}\n");
        Files.writeString(Path.of(out), j);
        System.out.println("\nerrors:"); ERR.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> System.out.printf("  %-60s %d%n", e.getKey(), e.getValue().sum()));
        System.out.println("counters:"); CNT.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> System.out.printf("  %-60s %d%n", e.getKey(), e.getValue().sum()));
        System.out.println("summary written to " + out);
    }
    static boolean gate() {
        boolean pass = true;
        for (var e : HIST.entrySet()) {
            String k = e.getKey();
            if (!k.startsWith("steady ")) continue;
            String m = k.substring(k.indexOf('/') + 1);
            if (!(m.startsWith("List") || m.startsWith("Get") || m.startsWith("Count")) || k.endsWith("/GetReport")) continue;
            double p95 = e.getValue().pct(.95) / 1000, p99 = e.getValue().pct(.99) / 1000;
            if (gateP95 > 0 && p95 > gateP95) { System.out.printf("GATE FAIL %s p95 %.1f ms > %.1f%n", k, p95, gateP95); pass = false; }
            if (gateP99 > 0 && p99 > gateP99) { System.out.printf("GATE FAIL %s p99 %.1f ms > %.1f%n", k, p99, gateP99); pass = false; }
        }
        if (gateErrorPct >= 0) {
            long total = HIST.entrySet().stream().filter(x -> !x.getKey().startsWith("ramp ") && !x.getKey().contains(" event.")).mapToLong(x -> x.getValue().count.sum()).sum();
            long errors = ERR.entrySet().stream().filter(x -> !x.getKey().startsWith("ramp ")).mapToLong(x -> x.getValue().sum()).sum();
            double pct = total == 0 ? 0 : 100.0 * errors / total;
            if (pct > gateErrorPct) { System.out.printf("GATE FAIL errors %.3f %% > %.3f %%%n", pct, gateErrorPct); pass = false; }
        }
        System.out.println(pass ? "GATE PASS" : "GATE FAIL");
        return pass;
    }
    static void appendMap(StringBuilder j, Map<String, LongAdder> m) {
        List<String> ks = new ArrayList<>(m.keySet()); Collections.sort(ks);
        for (int i = 0; i < ks.size(); i++) j.append(i == 0 ? "\n    " : ",\n    ").append('"').append(ks.get(i).replace("\"", "'")).append("\": ").append(m.get(ks.get(i)).sum());
        if (!ks.isEmpty()) j.append("\n  ");
    }

    static void usage() {
        System.out.println("""
            java -Xmx2g LoadGen.java [options]
              --base URL[,URL]     target base URL(s); users are spread round-robin (default http://127.0.0.1:8080)
              --token-url URL      token endpoint of the Keycloak realm (default http://127.0.0.1:8081/realms/mayday/protocol/openid-connect/token)
              --keycloak-admin U:P administrator of that Keycloak, creates the accounts of the users (default admin:admin)
              --users N            concurrent virtual users (default 50)
              --ramp S             seconds to start all users, evenly spaced (default 30)
              --duration S         seconds to run after the ramp ends (default 120)
              --out FILE           JSON summary (default loadgen-result.json)
              --idle F --browse F  persona shares; the rest are writers (default 0.70 / 0.25 / 0.05)
              --cold F             share of users with an empty browser cache (default 0.30)
              --think S            mean think time of a browsing user in seconds (default 30; idle x20, writers x1.5)
              --alerts-per-min R   alert intake rate on POST /api/v1/alerts (default 7 = ~10K/day; 0 = off)
              --fingerprints N     distinct alert fingerprints, controls dedup ratio (default 2000)
              --write-prob F       chance that a writer writes after a navigation, x2 (default 0.25)
              --clients N          HttpClient instances (selector threads); default users/1000, at least 1
              --no-react           do not reload on live events   --no-streams   no EventService.Subscribe
              --interval S         progress line period (default 10)   --run-id ID   part of the user names
              --burst N --burst-at S  N alerts in 10 s, S seconds after the ramp (default: middle of the hold); stats per phase
              --session S          mean session length in seconds (exponential); then sign out, new connections, sign in (0 = never)
              --metrics URL        server /metrics, read before the ramp and at the end of steady state: memory and threads per user
              --shared-connections all users share a few HttpClients (old behaviour); default: one client per user like browsers
              --gate-p95 MS --gate-p99 MS --gate-errors PCT   exit 1 when any unary read (List*, Get*, Count*, except GetReport)
                                   is over the latency limit or the error share of all requests is over PCT
            """);
    }

    public static void main(String[] a) throws Exception {
        for (int i = 0; i < a.length; i++) {
            switch (a[i]) {
                case "--base" -> bases = a[++i].split(",");
                case "--token-url" -> tokenUrl = a[++i];
                case "--keycloak-admin" -> keycloakAdmin = a[++i];
                case "--users" -> users = Integer.parseInt(a[++i]);
                case "--ramp" -> rampSec = Integer.parseInt(a[++i]);
                case "--duration" -> durationSec = Integer.parseInt(a[++i]);
                case "--out" -> out = a[++i];
                case "--idle" -> idleFrac = Double.parseDouble(a[++i]);
                case "--browse" -> browseFrac = Double.parseDouble(a[++i]);
                case "--cold" -> coldFrac = Double.parseDouble(a[++i]);
                case "--think" -> thinkMean = Double.parseDouble(a[++i]);
                case "--alerts-per-min" -> alertsPerMin = Double.parseDouble(a[++i]);
                case "--fingerprints" -> fingerprints = Integer.parseInt(a[++i]);
                case "--write-prob" -> writeProb = Double.parseDouble(a[++i]);
                case "--clients" -> clientsN = Integer.parseInt(a[++i]);
                case "--interval" -> intervalSec = Integer.parseInt(a[++i]);
                case "--run-id" -> runId = a[++i];
                case "--no-react" -> react = false;
                case "--no-streams" -> streams = false;
                case "--burst" -> burstN = Integer.parseInt(a[++i]);
                case "--burst-at" -> burstAt = Integer.parseInt(a[++i]);
                case "--session" -> sessionMean = Integer.parseInt(a[++i]);
                case "--metrics" -> metricsUrl = a[++i];
                case "--shared-connections" -> browserConnections = false;
                case "--gate-p95" -> gateP95 = Double.parseDouble(a[++i]);
                case "--gate-p99" -> gateP99 = Double.parseDouble(a[++i]);
                case "--gate-errors" -> gateErrorPct = Double.parseDouble(a[++i]);
                case "-h", "--help" -> { usage(); return; }
                default -> { System.err.println("unknown option " + a[i]); usage(); System.exit(2); }
            }
        }
        // Long keep-alive: the default 30 s closes pooled connections between page views and fills the port range with TIME_WAIT.
        System.setProperty("jdk.httpclient.keepalive.timeout", "900");
        System.setProperty("jdk.httpclient.connectionPoolSize", "0");
        int n = clientsN > 0 ? clientsN : Math.max(1, (users + 999) / 1000);
        clients = new HttpClient[n];
        for (int i = 0; i < n; i++)
            clients[i] = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).executor(Executors.newVirtualThreadPerTaskExecutor()).build();
        System.out.printf("run %s: %d users over %ds, then %ds; bases=%s clients=%d%n", runId, users, rampSec, durationSec, String.join(",", bases), n);
        discoverAssets();
        createAccounts();

        snapshot("idle");
        Thread.ofVirtual().start(LoadGen::ticker);
        Thread.ofVirtual().start(LoadGen::intake);
        long start = System.currentTimeMillis();
        for (int i = 0; i < users; i++) {
            waitUntil(start + (long) i * rampSec * 1000L / Math.max(1, users));
            User u = new User(i);
            VT.submit(u::run);
            USERS.add(u);
        }
        long rampEnd = start + rampSec * 1000L, end = rampEnd + durationSec * 1000L;
        waitUntil(rampEnd);
        PHASE = "steady";
        long burstStart = burstN > 0 ? rampEnd + 1000L * (burstAt >= 0 ? burstAt : durationSec / 2) : Long.MAX_VALUE;
        waitUntil(Math.min(end, burstStart));
        snapshot("steady");
        if (burstStart < end) {
            PHASE = "burst";
            System.out.println("burst: " + burstN + " alerts in 10 s");
            Thread.ofVirtual().start(() -> burst(burstN));
            long recovery = burstStart + 60_000L;
            waitUntil(Math.min(end, recovery));
            PHASE = "recovery";
            waitUntil(end);
        }
        stopping = true;
        STOP.countDown();
        for (User u : USERS) { try { if (u.stream != null) u.stream.close(); } catch (Exception ignored) {} }
        VT.shutdown();
        VT.awaitTermination(40, TimeUnit.SECONDS);
        report((System.currentTimeMillis() - start) / 1000.0);
        System.exit(gate() ? 0 : 1);
    }
    static final List<User> USERS = Collections.synchronizedList(new ArrayList<>());

    /** Like one browser: its own connection pool (HTTP/1.1, keep-alive), so the server sees one set of sockets per person. */
    static HttpClient newClient() {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).executor(VT).build();
    }

    /** Alerts that fire again during an outage: [n] signals in 10 s on the fingerprints of the open seed alerts. */
    static void burst(int n) {
        User u = new User(0);
        if (!u.login()) return;
        String[] teams = {"checkout", "billing", "sre", "identity"}, sevs = {"SEV1", "SEV2", "SEV3", "SEV3", "SEV4", "SEV4", "SEV4", "SEV5"};
        for (int i = 1; i <= n && !stopping; i++) {
            String json = "{\"title\":\"Seed alert " + i + " on svc-" + (i % 50) + "\",\"team\":\"" + teams[i % 4] + "\",\"severity\":\"" + sevs[i % 8]
                + "\",\"source\":\"prometheus\",\"fingerprint\":\"seed-" + i + "\",\"labels\":{\"service\":\"svc-" + (i % 50) + "\"}}";
            VT.submit(() -> http(u, "intake.burst", HttpRequest.newBuilder(URI.create(u.base + "/api/v1/alerts"))
                .header("Content-Type", "application/json").header("X-Requested-With", "mayday").header("Authorization", u.bearer())
                .POST(HttpRequest.BodyPublishers.ofString(json)), true));
            sleepUntilStop(10_000L / n);
        }
    }

    /** Server memory and threads from its /metrics, to compute the cost of one user. */
    static void snapshot(String name) {
        if (metricsUrl == null) return;
        Map<String, Double> m = new LinkedHashMap<>();
        try {
            String text = clients[0].send(HttpRequest.newBuilder(URI.create(metricsUrl)).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString()).body();
            for (String line : text.split("\n")) {
                if (line.startsWith("#") || line.isBlank()) continue;
                String key = line.substring(0, line.lastIndexOf(' ')); double v = Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
                String name0 = key.contains("{") ? key.substring(0, key.indexOf('{')) : key;
                switch (name0) {
                    case "jvm_gc_live_data_size_bytes", "jvm_threads_live_threads", "mayday_live_connections", "process_cpu_usage" -> m.merge(name0, v, Double::sum);
                    case "jvm_memory_used_bytes" -> m.merge(key.contains("area=\"heap\"") ? "heap_used_bytes" : "nonheap_used_bytes", v, Double::sum);
                    case "jvm_buffer_memory_used_bytes" -> { if (key.contains("id=\"direct\"")) m.merge("direct_buffer_bytes", v, Double::sum); }
                    default -> {}
                }
            }
        } catch (Exception e) { err("metrics exc=" + e.getClass().getSimpleName()); }
        m.put("users", (double) activeUsers.get());
        SERVER.put(name, m);
    }
}
