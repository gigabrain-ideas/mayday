package mayday.audit.domain.model

import mayday.policy.domain.model.SettingLocked
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Unauthenticated
import kotlin.test.Test
import kotlin.test.assertEquals

/** A security reviewer filters the audit stream by outcome. gRPC calls, HTTP requests and tool calls use the same rule. */
class AuditOutcomeTest {
    @Test
    fun `a call that Mayday refuses to the caller is denied, any other error is a failure`() {
        val refusals = listOf(Forbidden(), Unauthenticated(), SettingLocked("An administrator locked the setting"))
        val failures = listOf(Invalid("title is required"), NotFound("Alert"), Conflict("The alert changed"))

        assertEquals(List(3) { AuditOutcome.DENIED }, refusals.map { AuditOutcome.of(it.code) })
        assertEquals(List(3) { AuditOutcome.FAILURE }, failures.map { AuditOutcome.of(it.code) })
        assertEquals(AuditOutcome.SUCCESS, AuditOutcome.of(null))
    }
}
