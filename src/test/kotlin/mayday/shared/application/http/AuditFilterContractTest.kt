package mayday.shared.application.http

import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.primary.AuditTrail
import mayday.shared.domain.secondary.Telemetry
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.Test
import kotlin.test.assertEquals

/** MAYDAY_AUDIT_READS=false drops the allowed reads from the audit stream, so each HTTP request is classed as a read or a change. */
class AuditFilterContractTest {
    private val entries = mutableListOf<AuditEntry>()
    private val filter =
        AuditFilter(
            object : AuditTrail {
                override fun emit(entry: AuditEntry) {
                    entries += entry
                }
            },
            Telemetry.noop,
        )

    private fun recordedAsRead(
        method: String,
        path: String,
    ): Boolean {
        entries.clear()
        filter.doFilter(MockHttpServletRequest(method, path), MockHttpServletResponse(), MockFilterChain())
        return entries.single().read
    }

    @Test
    fun `an MCP request is a read, because each tool call has its own record, and an alert that a monitoring system sends is a change`() {
        assertEquals(true, recordedAsRead("POST", "/mcp"))
        assertEquals(true, recordedAsRead("POST", "/%6Dcp"))
        assertEquals(false, recordedAsRead("POST", "/api/v1/alerts"))
        assertEquals(true, recordedAsRead("GET", "/scim/v2/Users"))
    }
}
