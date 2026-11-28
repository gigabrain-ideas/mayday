package mayday

import kotlinx.coroutines.runBlocking
import mayday.adapters.postgres.Pool
import mayday.adapters.postgres.PostgresStore
import mayday.shared.InProcessEventBus

/**
 * `java -jar mayday.jar demo-data`: writes the demo dataset ([Demo.seed]) directly to PostgreSQL, before Mayday starts.
 * No HTTP, no running Mayday, no events and no audit records: past data is not something Mayday takes in.
 * Reads MAYDAY_DATABASE_URL, MAYDAY_DATABASE_USER, MAYDAY_DATABASE_PASSWORD and MAYDAY_SECRET_KEY.
 * Idempotent ([Demo.seed]): on an empty database it writes the dataset, after a complete run it writes nothing, after a run that
 * stopped halfway it writes what is missing. Each start of the compose stack runs it. It writes nothing into a database whose
 * incidents the demo did not write ([Demo.foreignData]).
 */
object DemoData {
    fun main(env: Map<String, String> = System.getenv()): Int {
        val url = env["MAYDAY_DATABASE_URL"]?.trim().orEmpty()
        if (url.isEmpty()) {
            System.err.println("demo-data: set MAYDAY_DATABASE_URL (PostgreSQL). The in-memory store gets its demo data from Mayday itself.")
            return 2
        }
        val jdbc = if (url.startsWith("jdbc:")) url else "jdbc:$url"
        val pool = Pool.of(jdbc, env["MAYDAY_DATABASE_USER"]?.ifBlank { null }, env["MAYDAY_DATABASE_PASSWORD"]?.ifBlank { null }, 4)
        val app = App(AppSettings(secretKey = env["MAYDAY_SECRET_KEY"].orEmpty()), Ports.postgres(PostgresStore(pool), InProcessEventBus()))
        return try {
            val written = runBlocking { write(app) }
            println(if (written) "demo-data: the demo dataset is complete" else "demo-data: the database has incidents that the demo did not write, nothing written")
            0
        } finally {
            app.stop()
        }
    }

    /** Writes what is missing of the dataset. False, and nothing written, when the store has incidents that the demo did not write. */
    suspend fun write(app: App): Boolean {
        if (Demo.foreignData(app)) return false
        Demo.seed(app)
        return true
    }
}
