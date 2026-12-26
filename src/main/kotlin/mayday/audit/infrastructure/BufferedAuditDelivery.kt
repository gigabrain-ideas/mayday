package mayday.audit.infrastructure

import mayday.audit.domain.model.SinkStats
import mayday.audit.domain.secondary.AuditBatch
import mayday.audit.domain.secondary.AuditDelivery
import mayday.audit.domain.secondary.AuditSink
import org.springframework.core.task.TaskExecutor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Each sink has its own thread, buffer of [sinkBuffer] records and retries, so a slow or failing sink does not hold up the others.
 * A full buffer loses its oldest batches.
 */
class BufferedAuditDelivery(
    sinks: List<AuditSink>,
    private val sinkBuffer: Int,
    executor: TaskExecutor,
) : AuditDelivery,
    AutoCloseable {
    private val log = Logger.getLogger("mayday.audit")

    /** Each worker notifies it after a batch, so [flush] wakes at once. */
    private val progress = Object()
    private val workers = sinks.map { Worker(it) }.onEach { executor.execute(it::loop) }

    override fun offer(batch: AuditBatch) = workers.forEach { it.offer(batch) }

    override fun stats() = workers.map { it.stats() }

    override fun flush(timeoutMs: Long): Boolean {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        synchronized(progress) {
            while (!workers.all { it.idle }) {
                val left = end - System.nanoTime()
                if (left <= 0) return false
                TimeUnit.NANOSECONDS.timedWait(progress, left)
            }
        }
        return true
    }

    override fun close() = workers.forEach { it.stop() }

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

        @Volatile private var thread: Thread? = null

        /** Counted down on [stop], so a retry wait ends at once. */
        private val stopped = CountDownLatch(1)

        val idle get() = pending.get() == 0L && !writing

        fun offer(b: AuditBatch) {
            synchronized(this) {
                while (pending.get() + b.size > sinkBuffer) {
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
            thread?.interrupt()
        }

        fun loop() {
            thread = Thread.currentThread()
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
                synchronized(progress) { progress.notifyAll() }
            }
        }

        private fun backoff(attempt: Int) = minOf(30_000L, 250L shl minOf(attempt, 7))
    }
}
