package mayday.audit.domain.model

data class AuditSettings(
    /** Record allowed reads. Denied reads are always recorded. */
    val reads: Boolean = true,
    /** Records that wait for the writer, in each of the two lanes (security, allowed reads). When a lane is full, Mayday drops new records of that lane and reports the count. */
    val capacity: Int = 65_536,
    val batchSize: Int = 500,
    /** Records that wait per sink while the sink is down. Then the oldest batches are dropped. */
    val sinkBuffer: Int = 200_000,
    /** The name of the hash chain of this process. */
    val instance: String,
)

data class SinkStats(
    val name: String,
    val delivered: Long,
    val failures: Long,
    val dropped: Long,
    val pending: Long,
    val lastError: String?,
)

data class AuditStats(
    val accepted: Long,
    val dropped: Long,
    val sinks: List<SinkStats>,
    val securityDropped: Long = 0,
    val readsDropped: Long = 0,
)
