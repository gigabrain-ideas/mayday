package mayday.chat.application

import kotlinx.coroutines.CompletableDeferred
import mayday.audit.domain.model.AuditContext
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditSource
import mayday.audit.domain.primary.AuditTrail
import mayday.eventually
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.shared.application.http.AuditFilter
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.suspendTest
import org.springframework.mock.web.MockHttpServletRequest
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a person in a chat can count on after the chat product got its answer. */
class ChatWorkTest {
    private val records = ConcurrentLinkedQueue<AuditEntry>()
    private val work =
        ChatWork(
            object : AuditTrail {
                override fun emit(entry: AuditEntry) {
                    records += entry
                }
            },
        )

    @Test
    fun `Mayday restarts while a person declares an incident, and the person still gets the result`() =
        suspendTest {
            val request = MockHttpServletRequest("POST", "/msteams/messages")
            request.setAttribute(AuditFilter.CONTEXT, AuditContext(AuditSource("msteams")))
            val person = Principal(Actor.User(Ids.new(), "member"), null, OrgRole.MEMBER, emptySet())
            val started = CompletableDeferred<Unit>()
            val declared = CompletableDeferred<String>()
            val shown = ConcurrentLinkedQueue<String>()
            work.run(
                request,
                principal = { person },
                act = {
                    started.complete(Unit)
                    declared.await()
                },
                show = { shown += it },
                refuse = { shown += "refused: $it" },
            )
            started.await()

            val shutdown = thread { work.destroy() }
            eventually { shutdown.state !in setOf(Thread.State.NEW, Thread.State.RUNNABLE) }
            declared.complete("SEV2 declared.")
            shutdown.join()

            assertEquals(listOf("SEV2 declared."), shown.toList())
            assertEquals(listOf(AuditOutcome.SUCCESS), records.map { it.outcome })
        }
}
