package mayday.audit.domain.model

import mayday.shared.domain.model.Ids

data class AuditSettings(
    /** Record allowed reads. Denied reads are always recorded. */
    val reads: Boolean = true,
    /** Records that wait for the writer, in each of the two lanes (security, allowed reads). When a lane is full, Mayday drops new records of that lane and reports the count. */
    val capacity: Int = 65_536,
    val batchSize: Int = 500,
    /** Records that wait per sink while the sink is down. Then the oldest batches are dropped. */
    val sinkBuffer: Int = 200_000,
    val instance: String = defaultInstance(),
) {
    companion object {
        /** Host (pod) name and a boot id: each process start begins a new hash chain. */
        fun defaultInstance(): String {
            val host =
                System.getenv("HOSTNAME")?.takeIf { it.isNotBlank() }
                    ?: runCatching {
                        java.net.InetAddress
                            .getLocalHost()
                            .hostName
                    }.getOrDefault("mayday")
            return "$host/${Ids.new().toString().takeLast(8)}"
        }
    }
}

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
