package mayday.audit.infrastructure

import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditRecord
import mayday.audit.domain.model.AuditSettings
import mayday.audit.domain.model.AuditStats
import mayday.audit.domain.model.SinkStats
import mayday.audit.domain.primary.AuditHealth
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.secondary.AuditBatch
import mayday.audit.domain.secondary.AuditSink
import mayday.shared.infrastructure.json.JSON
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The audit stream. [emit] puts the entry in a bounded queue and returns. One writer thread numbers the records,
 * chains them with HMAC-SHA256 and hands each batch to every sink. Each sink has its own thread, buffer and retries,
 * so a slow or failing sink does not hold up the others or the requests.
 */
class AuditLog(
    sinks: List<AuditSink>,
    private val settings: AuditSettings,
    key: ByteArray,
    private val clock: Clock = Clock.systemUTC(),
    private val traceId: () -> String? = { null },
    details: Map<String, String> = emptyMap(),
) : AuditTrail,
    AuditHealth,
    AutoCloseable {
    private val log = Logger.getLogger("mayday.audit")

    /**
     * Two lanes of [AuditSettings.capacity] each. Allowed reads are the bulk of the records under load (list reloads); they have their
     * own lane, so a flood of reads never pushes out a sign-in, a denial, a write or an admin action. The writer empties the security
     * lane first.
     */
    private val security = ArrayBlockingQueue<Pending>(settings.capacity)
    private val readLane = ArrayBlockingQueue<Pending>(settings.capacity)

    /** One permit for each accepted record: the writer wakes at once, whichever lane the record is in. */
    private val wake = java.util.concurrent.Semaphore(0)
    private val accepted = AtomicLong()
    private val securityDropped = AtomicLong()
    private val readsDropped = AtomicLong()
    private val securityReported = AtomicLong()
    private val readsReported = AtomicLong()
    private val workers = sinks.map { Worker(it) }
    private val chain = HashChain(settings.instance, key)
    private val unhanded = AtomicLong()

    @Volatile private var running = true

    /** Test seam: the writer calls it before it takes records from the queue. */
    @Volatile internal var beforeTake: (() -> Unit)? = null

    /** The writer and the sink workers notify it after each change of [unhanded] or a sink buffer, so [flush] wakes at once. */
    private val progress = Object()
    private val writer =
        Thread(::writeLoop, "mayday-audit").apply {
            isDaemon = true
            start()
        }

    init {
        emit(
            AuditEntry(
                AuditCategory.SYSTEM,
                "audit.started",
                AuditActor.system,
                details = details + mapOf("sinks" to sinks.joinToString(",") { it.name }, "reads" to settings.reads.toString()),
            ),
        )
    }

    override val instance: String get() = settings.instance
    override val reads: Boolean get() = settings.reads

    override fun emit(entry: AuditEntry) {
        if (!running) return
        if (entry.read && entry.outcome == AuditOutcome.SUCCESS && !settings.reads) return
        val pending = Pending(entry, clock.instant(), entry.traceId ?: runCatching { traceId() }.getOrNull()?.takeIf { it.isNotEmpty() })
        val read = entry.read && entry.outcome == AuditOutcome.SUCCESS
        unhanded.incrementAndGet()
        if ((if (read) readLane else security).offer(pending)) {
            accepted.incrementAndGet()
            wake.release()
        } else {
            unhanded.decrementAndGet()
            (if (read) readsDropped else securityDropped).incrementAndGet()
            progressed()
        }
    }

    override fun stats() =
        AuditStats(
            accepted.get(),
            securityDropped.get() + readsDropped.get(),
            workers.map {
                it.stats()
            },
            securityDropped.get(),
            readsDropped.get(),
        )

    /** Waits until every accepted record reached every sink or [timeoutMs] passed. Returns true when all were delivered. */
    fun flush(timeoutMs: Long = 10_000): Boolean {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        synchronized(progress) {
            while (unhanded.get() != 0L || !workers.all { it.idle }) {
                val left = end - System.nanoTime()
                if (left <= 0) return false
                TimeUnit.NANOSECONDS.timedWait(progress, left)
            }
        }
        return true
    }

    private fun progressed() = synchronized(progress) { progress.notifyAll() }

    override fun close() {
        if (!running) return
        emit(AuditEntry(AuditCategory.SYSTEM, "audit.stopped", AuditActor.system))
        flush()
        running = false
        writer.interrupt()
        workers.forEach { it.stop() }
    }

    private fun writeLoop() {
        val batch = ArrayList<Pending>(settings.batchSize)
        while (running || security.isNotEmpty() || readLane.isNotEmpty()) {
            try {
                beforeTake?.invoke()
                if (security.isEmpty() && readLane.isEmpty()) wake.tryAcquire(200, TimeUnit.MILLISECONDS)
                wake.drainPermits()
                security.drainTo(batch, settings.batchSize)
                readLane.drainTo(batch, settings.batchSize - batch.size)
                if (batch.isEmpty()) continue
                val out = ArrayList<AuditRecord>(batch.size + 1)
                val lostSecurity = securityDropped.get() - securityReported.get()
                val lostReads = readsDropped.get() - readsReported.get()
                if (lostSecurity + lostReads > 0) {
                    securityReported.addAndGet(lostSecurity)
                    readsReported.addAndGet(lostReads)
                    out +=
                        stamp(
                            Pending(
                                AuditEntry(
                                    AuditCategory.SYSTEM,
                                    "audit.dropped",
                                    AuditActor.system,
                                    AuditOutcome.FAILURE,
                                    reason = "queue_full",
                                    details =
                                        mapOf(
                                            "count" to (lostSecurity + lostReads).toString(),
                                            "security" to lostSecurity.toString(),
                                            "reads" to lostReads.toString(),
                                        ),
                                ),
                                clock.instant(),
                                null,
                            ),
                        )
                }
                batch.forEach { out += stamp(it) }
                val lines = out.map { JSON.encodeToString(AuditRecordLine.serializer(), it.toLine()) }
                val b = AuditBatch(out, lines)
                workers.forEach { it.offer(b) }
            } catch (_: InterruptedException) {
                if (!running && security.isEmpty() && readLane.isEmpty()) break
            } catch (e: Exception) {
                log.log(Level.SEVERE, "Audit writer failed", e)
            } finally {
                unhanded.addAndGet(-batch.size.toLong())
                batch.clear()
                progressed()
            }
        }
    }

    private fun stamp(p: Pending): AuditRecord = chain.append(p.entry, p.time, p.traceId)

    private inner class Worker(
        private val sink: AuditSink,
    ) {
        private val batches = LinkedBlockingDeque<AuditBatch>()
        private val pending = AtomicLong()
        private val delivered = AtomicLong()
        private val failures = AtomicLong()
        private val lost = AtomicLong()

        @Volatile private var lastError: String? = null

        @Volatile private var writing = false

        @Volatile private var alive = true

        /** Counted down on [stop], so a retry wait ends at once. */
        private val stopped = java.util.concurrent.CountDownLatch(1)
        private val thread =
            Thread(::loop, "mayday-audit-${sink.name}").apply {
                isDaemon = true
                start()
            }

        val idle get() = pending.get() == 0L && !writing

        fun offer(b: AuditBatch) {
            synchronized(this) {
                while (pending.get() + b.size > settings.sinkBuffer) {
                    val old = batches.pollFirst() ?: break
                    pending.addAndGet(-old.size.toLong())
                    lost.addAndGet(old.size.toLong())
                }
                pending.addAndGet(b.size.toLong())
                batches.addLast(b)
            }
        }

        fun stats() = SinkStats(sink.name, delivered.get(), failures.get(), lost.get(), pending.get(), lastError)

        fun stop() {
            alive = false
            stopped.countDown()
            thread.interrupt()
        }

        private fun loop() {
            while (alive) {
                val b =
                    try {
                        batches.takeFirst()
                    } catch (_: InterruptedException) {
                        break
                    }
                writing = true
                var attempt = 0
                while (true) {
                    try {
                        sink.write(b)
                        delivered.addAndGet(b.size.toLong())
                        if (lastError != null) log.info("Audit sink ${sink.name} delivers again")
                        lastError = null
                        break
                    } catch (e: Exception) {
                        failures.incrementAndGet()
                        if (lastError == null) log.log(Level.WARNING, "Audit sink ${sink.name} failed; Mayday retries", e)
                        lastError = e.javaClass.simpleName + (e.message?.let { ": ${it.take(200)}" } ?: "")
                        if (!alive || (!running && attempt >= 2)) {
                            lost.addAndGet(b.size.toLong())
                            break
                        }
                        val stopping =
                            try {
                                stopped.await(backoff(attempt++), TimeUnit.MILLISECONDS)
                            } catch (_: InterruptedException) {
                                true
                            }
                        if (stopping) {
                            lost.addAndGet(b.size.toLong())
                            break
                        }
                    }
                }
                synchronized(this) { pending.addAndGet(-b.size.toLong()) }
                writing = false
                progressed()
            }
        }

        private fun backoff(attempt: Int) = minOf(30_000L, 250L shl minOf(attempt, 7))
    }
}

private data class Pending(
    val entry: AuditEntry,
    val time: Instant,
    val traceId: String?,
)
