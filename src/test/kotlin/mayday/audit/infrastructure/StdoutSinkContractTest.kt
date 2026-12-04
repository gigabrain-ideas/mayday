package mayday.audit.infrastructure

import mayday.audit.domain.secondary.AuditSinkContract
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream

class StdoutSinkContractTest : AuditSinkContract() {
    private val out = ByteArrayOutputStream()

    override fun sink() = StdoutSink(PrintStream(out, true, Charsets.UTF_8))

    override fun received() = out.toString(Charsets.UTF_8).lines().filter { it.isNotBlank() }

    override fun broken() =
        StdoutSink(
            PrintStream(
                object : OutputStream() {
                    override fun write(b: Int) = throw java.io.IOException("closed")
                },
            ),
        )
}
