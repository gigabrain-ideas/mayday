package acme.shop

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.TimeUnit

/** One progress line of LoadGen ("t=  30s users= 1000 … rps=  412 err=    0 p50=… p95=… p99=…"). */
data class LoadSample(
    val t: Int,
    val users: Int,
    val streams: Int,
    val rps: Int,
    val errors: Int,
    val p50: Double,
    val p95: Double,
    val p99: Double,
)

data class LoadSettings(
    val users: Int = 1000,
    val rampSeconds: Int = 60,
    val durationSeconds: Int = 300,
    val writes: Boolean = false,
)

/**
 * Demo load: runs `load/LoadGen.java` (the generator of Mayday's `make load`, unchanged) as a child process against the gateway of
 * the local stack. Virtual users sign in at Keycloak, open lists and read alerts and incidents at random, with live updates.
 * This load is for watching Mayday in Grafana; it is no benchmark (the stack shares the machine's CPUs). `make load` stays the
 * benchmark: it uses its own containers, and this runner refuses to start while a benchmark answers on [benchmarkProbe].
 */
class LoadRunner(
    private val gatewayUrl: String,
    private val tokenUrl: String,
    private val metricsUrl: String?,
    private val loadGenClasspath: String,
    private val benchmarkProbe: String?,
    private val java: String =
        ProcessHandle
            .current()
            .info()
            .command()
            .orElse("java"),
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
) {
    @Volatile private var process: Process? = null

    @Volatile var settings: LoadSettings? = null
        private set

    @Volatile var startedAt: Instant? = null
        private set

    @Volatile var last: LoadSample? = null
        private set

    @Volatile var exitCode: Int? = null
        private set
    val output = ConcurrentLinkedDeque<String>()

    val running: Boolean get() = process?.isAlive == true

    /** The LoadGen arguments. A fixed run id reuses the same virtual users in every run, so the demo directory does not grow. */
    fun command(s: LoadSettings): List<String> =
        listOf(
            java,
            "-Xmx1g",
            "-XX:+UseZGC",
            "-Djdk.httpclient.keepalive.timeout=900",
            "-cp",
            loadGenClasspath,
            "LoadGen",
            "--base",
            gatewayUrl,
            "--token-url",
            tokenUrl,
            "--users",
            "${s.users}",
            "--ramp",
            "${s.rampSeconds}",
            "--duration",
            "${s.durationSeconds}",
            "--run-id",
            "demo",
            "--interval",
            "5",
            "--out",
            "/tmp/loadgen-demo.json",
        ) + (if (s.writes) emptyList() else listOf("--write-prob", "0", "--alerts-per-min", "0")) +
            (metricsUrl?.let { listOf("--metrics", it) } ?: emptyList())

    /** Null when started; otherwise why not. */
    @Synchronized
    fun start(s: LoadSettings): String? {
        if (running) return "A load run is already running."
        if (s.users !in 1..20_000 || s.rampSeconds !in 0..3600 ||
            s.durationSeconds !in 10..7200
        ) {
            return "Users 1 to 20,000, ramp 0 to 3,600 s, duration 10 to 7,200 s."
        }
        if (benchmarkRunning()) {
            return "A benchmark (make load) is running on this machine. " +
                "Start the demo load after it ends, so its numbers stay valid."
        }
        output.clear()
        last = null
        exitCode = null
        val p = ProcessBuilder(command(s)).redirectErrorStream(true).start()
        process = p
        settings = s
        startedAt = Instant.now()
        Thread.ofVirtual().start {
            p.inputStream.bufferedReader().forEachLine { line ->
                output.addLast(line)
                while (output.size > 400) output.pollFirst()
                parse(line)?.let { last = it }
            }
            exitCode = p.waitFor()
        }
        return null
    }

    @Synchronized
    fun stop() {
        process?.let { p ->
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        }
    }

    private fun benchmarkRunning(): Boolean =
        benchmarkProbe?.let { url ->
            runCatching {
                http
                    .send(
                        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).build(),
                        HttpResponse.BodyHandlers.discarding(),
                    ).statusCode() in
                    200..299
            }.getOrDefault(false)
        } ?: false

    companion object {
        private val LINE =
            Regex(
                """t=\s*(\d+)s users=\s*(\d+) streams=\s*(\d+) inflight=\s*\d+ rps=\s*(\d+) err=\s*(\d+) p50=\s*([\d.,]+)ms p95=\s*([\d.,]+)ms p99=\s*([\d.,]+)ms""",
            )

        private fun num(s: String) = s.replace(',', '.').toDouble()

        fun parse(line: String): LoadSample? =
            LINE.find(line)?.groupValues?.let { g ->
                LoadSample(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), num(g[6]), num(g[7]), num(g[8]))
            }
    }
}
