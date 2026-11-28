package mayday.simulator

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.InetSocketAddress
import java.net.URLEncoder
import java.time.Instant

/** Settings of the simulator, from the environment of its compose service. */
data class SimulatorConfig(
    val port: Int = 8090,
    /** Mayday as the simulator reaches it (the container name in compose). */
    val maydayUrl: String = "http://mayday:8080",
    /** Mayday as the browser of the person reaches it, for links on the control page. */
    val maydayPublicUrl: String = "http://localhost:8080",
    val grafanaPublicUrl: String = "http://localhost:3000",
    val alertToken: String = "",
    val otlpEndpoint: String? = null,
    val maydayMetricsUrl: String? = null,
    val loadGenClasspath: String = "/opt/mayday/load",
    val benchmarkProbe: String? = null,
) {
    companion object {
        fun from(env: Map<String, String>) = SimulatorConfig(
            port = env["SIM_PORT"]?.toIntOrNull() ?: 8090,
            maydayUrl = env["SIM_MAYDAY_URL"] ?: "http://mayday:8080",
            maydayPublicUrl = env["SIM_MAYDAY_PUBLIC_URL"] ?: "http://localhost:8080",
            grafanaPublicUrl = env["SIM_GRAFANA_PUBLIC_URL"] ?: "http://localhost:3000",
            alertToken = env["MAYDAY_ALERT_TOKEN"].orEmpty(),
            otlpEndpoint = env["SIM_OTLP_ENDPOINT"]?.ifBlank { null },
            maydayMetricsUrl = env["SIM_MAYDAY_METRICS_URL"]?.ifBlank { null },
            loadGenClasspath = env["SIM_LOADGEN_CLASSPATH"] ?: "/opt/mayday/load",
            benchmarkProbe = env["SIM_BENCHMARK_PROBE"]?.ifBlank { null },
        )
    }
}

/**
 * `java -jar mayday.jar simulator`: the demo simulator of the compose stack. It plays "Acme Shop", an application that Mayday
 * monitors: it publishes the shop's metrics and traces into the LGTM stack, starts scenarios that make alerts reach Mayday through
 * the real paths (Grafana rules and the webhook, or the alert intake as other tools send them), and runs demo load with LoadGen.
 * A control page on [SimulatorConfig.port] starts and stops all of it. It talks to Mayday over HTTP only, as a customer's
 * systems do, and never runs in production deployments.
 */
class Simulator(
    val config: SimulatorConfig,
    val shop: Shop = Shop(),
    sink: AlertSink = HttpIntake(config.maydayUrl, config.alertToken),
    speed: Double = 1.0,
    val load: LoadRunner = LoadRunner(config.maydayUrl, config.maydayMetricsUrl, config.loadGenClasspath, config.benchmarkProbe),
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val traces = ShopTraces(shop, config.otlpEndpoint)
    val runner = ScenarioRunner(scope, shop, sink, speed, ::traceUrl)
    private val server = HttpServer.create(InetSocketAddress(config.port), 0)
    val port: Int get() = server.address.port

    fun traceUrl(service: String): String? = traces.lastError[service]?.let { id ->
        val panes = """{"t":{"datasource":"tempo","queries":[{"refId":"A","datasource":{"type":"tempo","uid":"tempo"},"queryType":"traceql","query":"$id"}],"range":{"from":"now-1h","to":"now"}}}"""
        "${config.grafanaPublicUrl}/explore?schemaVersion=1&orgId=1&panes=" + URLEncoder.encode(panes, Charsets.UTF_8)
    }

    fun start(): Simulator {
        server.executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()
        server.createContext("/") { ex -> handle(ex) }
        server.start()
        scope.launch { while (isActive) { shop.tick(1.0); delay(1000) } }
        scope.launch { while (isActive) { traces.emit(); delay(2000) } }
        return this
    }

    override fun close() {
        runBlocking { runner.stopAll() }
        load.stop()
        scope.cancel()
        server.stop(0)
    }

    private fun handle(ex: HttpExchange) = ex.use {
        val path = ex.requestURI.path
        val method = ex.requestMethod
        try {
            when {
                method == "GET" && (path == "/" || path == "/index.html") -> send(ex, 200, "text/html; charset=utf-8", page())
                method == "GET" && path == "/metrics" -> send(ex, 200, "text/plain; version=0.0.4", shop.exposition())
                method == "GET" && path == "/api/state" -> send(ex, 200, JSON, state().toString())
                method == "POST" && path.startsWith("/api/scenarios/") -> {
                    val (id, action) = path.removePrefix("/api/scenarios/").split('/').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
                    val ok = when (action) {
                        "start" -> runner.start(id)
                        "stop" -> runBlocking { runner.stop(id) }
                        else -> false
                    }
                    if (ok) send(ex, 200, JSON, state().toString()) else send(ex, 404, JSON, error("Unknown scenario or action: $id/$action"))
                }
                method == "POST" && path == "/api/load/start" -> {
                    val body = ex.requestBody.readAllBytes().toString(Charsets.UTF_8).ifBlank { "{}" }
                    val o = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrElse { JsonObject(emptyMap()) }
                    fun int(k: String, d: Int) = runCatching { o[k]?.jsonPrimitive?.int }.getOrNull() ?: d
                    val s = LoadSettings(int("users", 1000), int("rampSeconds", 60), int("durationSeconds", 300), o["writes"]?.jsonPrimitive?.content == "true")
                    val refused = load.start(s)
                    if (refused == null) send(ex, 200, JSON, state().toString()) else send(ex, 409, JSON, error(refused))
                }
                method == "POST" && path == "/api/load/stop" -> { load.stop(); send(ex, 200, JSON, state().toString()) }
                method == "POST" && path == "/api/stop" -> { runBlocking { runner.stopAll() }; load.stop(); send(ex, 200, JSON, state().toString()) }
                else -> send(ex, 404, JSON, error("Not found"))
            }
        } catch (e: Exception) {
            send(ex, 500, JSON, error(e.message ?: e.javaClass.simpleName))
        }
    }

    fun state(): JsonObject = buildJsonObject {
        put("maydayUrl", config.maydayPublicUrl)
        put("grafanaUrl", config.grafanaPublicUrl)
        putJsonArray("scenarios") {
            for (sc in runner.scenarios) add(buildJsonObject {
                put("id", sc.id); put("title", sc.title); put("description", sc.description)
                put("path", sc.path.name.lowercase()); put("subject", sc.subject.name.lowercase()); put("minutes", sc.minutes)
                runner.startedAt(sc.id)?.let { put("startedAt", it.toString()) }
            })
        }
        putJsonArray("log") {
            for (e in runner.log.take(100)) add(buildJsonObject {
                put("at", e.at.toString()); put("scenario", e.scenario); put("text", e.text); put("error", e.error)
                if (e.alertId.isNotEmpty()) put("alertUrl", "${config.maydayPublicUrl}/alerts/${e.alertId}")
                if (e.incidentKey.isNotEmpty()) put("incidentUrl", "${config.maydayPublicUrl}/incidents/${e.incidentKey}")
            })
        }
        putJsonObject("shop") {
            for (s in shop.services) putJsonObject(s.name) { put("errorRatio", s.errorRatio); put("latencyMs", s.latencyMs); put("team", s.team) }
            put("queueDepth", shop.queueDepth.toLong()); put("loginFailuresPerSecond", shop.loginFailuresPerSecond)
        }
        putJsonObject("load") {
            put("running", load.running)
            load.settings?.let { s -> putJsonObject("settings") { put("users", s.users); put("rampSeconds", s.rampSeconds); put("durationSeconds", s.durationSeconds); put("writes", s.writes) } }
            load.startedAt?.let { put("startedAt", it.toString()) }
            load.exitCode?.let { put("exitCode", it) }
            load.last?.let { l -> putJsonObject("last") { put("t", l.t); put("users", l.users); put("streams", l.streams); put("rps", l.rps); put("errors", l.errors); put("p50", l.p50); put("p95", l.p95); put("p99", l.p99) } }
            putJsonArray("output") { load.output.toList().takeLast(30).forEach { add(it) } }
        }
        put("now", Instant.now().toString())
    }

    private fun page(): String = Simulator::class.java.getResource("/simulator/index.html")!!.readText()

    companion object {
        private const val JSON = "application/json"
        private fun error(message: String) = buildJsonObject { put("error", message) }.toString()

        private fun send(ex: HttpExchange, status: Int, type: String, body: String) {
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", type)
            ex.responseHeaders.add("Cache-Control", "no-store")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        fun main(env: Map<String, String> = System.getenv()): Int {
            val sim = Simulator(SimulatorConfig.from(env)).start()
            println("simulator: control page on port ${sim.port}, Mayday at ${sim.config.maydayUrl}")
            Runtime.getRuntime().addShutdownHook(Thread { sim.close() })
            Thread.currentThread().join()
            return 0
        }
    }
}
