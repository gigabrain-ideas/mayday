import com.microsoft.playwright.*;
import com.microsoft.playwright.options.LoadState;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Real-browser snappiness probe while a load test runs. Headless Chromium (Playwright for Java from the local Gradle cache).
 * Each sample: a fresh context (cold cache) signs in with dev login and opens /incidents; then a reload in the same context (warm).
 * Measures TTFB of the index, DOMContentLoaded, time until the incident list (rows or the empty state) is visible, the number
 * of requests, and the gRPC-Web calls per method in the first 6 seconds (shows the duplicate calls after the first live ping).
 *
 * java -cp "$PW_CP" BrowserProbe.java --base http://127.0.0.1:8080 --samples 10 --every 30 --out probe.csv
 */
public class BrowserProbe {
    public static void main(String[] a) throws Exception {
        String base = "http://127.0.0.1:8080", out = "browser-probe.csv";
        int samples = 5, every = 30, settle = 6000;
        for (int i = 0; i < a.length; i++) switch (a[i]) {
            case "--base" -> base = a[++i];
            case "--samples" -> samples = Integer.parseInt(a[++i]);
            case "--every" -> every = Integer.parseInt(a[++i]);
            case "--settle" -> settle = Integer.parseInt(a[++i]);
            case "--out" -> out = a[++i];
            default -> { System.err.println("options: --base URL --samples N --every S --settle MS --out FILE"); System.exit(2); }
        }
        Path csv = Path.of(out);
        if (!Files.exists(csv)) Files.writeString(csv, "epochMs,cache,ttfbMs,dclMs,listVisibleMs,loadMs,requests,bytes,grpcCalls,getMe,listIncidents,countAlerts,subscribe\n");
        // A timer gives one permit for each interval; the samples stay on this thread, because Playwright objects are bound to it.
        Semaphore tick = new Semaphore(0);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().factory());
        timer.scheduleAtFixedRate(tick::release, every, every, TimeUnit.SECONDS);
        try (Playwright pw = Playwright.create(); Browser browser = pw.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true))) {
            for (int s = 0; s < samples; s++) {
                long started = System.currentTimeMillis();
                try (BrowserContext ctx = browser.newContext()) {
                    Page page = ctx.newPage();
                    String email = "probe-" + started + "@load.test";
                    page.navigate(base + "/auth/dev-login?email=" + email + "&redirect=/incidents", new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.COMMIT));
                    page.waitForLoadState(LoadState.LOAD);
                    // The dev-login redirect already loaded the app once (cold). Measure a clean cold navigation in a new page of a new context with the cookie.
                    List<com.microsoft.playwright.options.Cookie> cookies = ctx.cookies();
                    try (BrowserContext cold = browser.newContext()) {
                        cold.addCookies(cookies);
                        sample(cold.newPage(), base, "cold", settle, csv);
                        sample(cold.newPage(), base, "warm", settle, csv);
                    }
                }
                if (s < samples - 1) {
                    tick.acquire();
                    tick.drainPermits();
                }
            }
        } finally {
            timer.shutdownNow();
        }
    }

    static void sample(Page page, String base, String cache, int settle, Path csv) throws Exception {
        Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        AtomicInteger reqs = new AtomicInteger();
        long[] bytes = {0};
        page.onRequest(r -> {
            reqs.incrementAndGet();
            String u = r.url();
            int i = u.indexOf("/mayday.v1.");
            if (i >= 0) calls.computeIfAbsent(u.substring(i + 11), k -> new AtomicInteger()).incrementAndGet();
        });
        page.onResponse(r -> { String l = r.headers().get("content-length"); if (l != null) bytes[0] += Long.parseLong(l); });
        long t0 = System.nanoTime();
        page.navigate(base + "/incidents", new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.COMMIT));
        page.locator("table tbody tr").or(page.getByText("No open incidents")).first().waitFor(new Locator.WaitForOptions().setTimeout(60_000));
        long visible = (System.nanoTime() - t0) / 1_000_000;
        page.waitForLoadState(LoadState.LOAD);
        Object nav = page.evaluate("() => { const n = performance.getEntriesByType('navigation')[0]; return [n.responseStart - n.startTime, n.domContentLoadedEventEnd - n.startTime, n.loadEventEnd - n.startTime]; }");
        @SuppressWarnings("unchecked") List<Number> n = (List<Number>) nav;
        page.waitForTimeout(settle);
        int grpc = calls.values().stream().mapToInt(AtomicInteger::get).sum();
        String row = String.format(Locale.ROOT, "%d,%s,%.1f,%.1f,%d,%.1f,%d,%d,%d,%d,%d,%d,%d%n", System.currentTimeMillis(), cache,
            n.get(0).doubleValue(), n.get(1).doubleValue(), visible, n.get(2).doubleValue(), reqs.get(), bytes[0], grpc,
            c(calls, "AuthService/GetMe"), c(calls, "IncidentService/ListIncidents"), c(calls, "AlertService/CountAlerts"), c(calls, "EventService/Subscribe"));
        Files.writeString(csv, row, StandardOpenOption.APPEND);
        System.out.printf("%s ttfb=%.1fms dcl=%.1fms listVisible=%dms requests=%d grpc=%s%n", cache, n.get(0).doubleValue(), n.get(1).doubleValue(), visible, reqs.get(), new TreeMap<>(calls));
        page.close();
    }

    static int c(Map<String, AtomicInteger> m, String k) { AtomicInteger v = m.get(k); return v == null ? 0 : v.get(); }
}
