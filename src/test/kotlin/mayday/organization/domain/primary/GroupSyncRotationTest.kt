package mayday.organization.domain.primary

import mayday.ComponentTest
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.asCaller
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertTrue

/** A person who loses a group leaves the on-call rotations of its team. */
@ComponentTest
@TestPropertySource(
    properties = [
        "mayday.admin-emails=admin@example.com",
        "mayday.groups.auto-create=true",
    ],
)
class GroupSyncRotationTest
    @Autowired
    constructor(
        private val identity: Identity,
        private val directory: Organization,
        private val onCall: OnCallSchedules,
        private val onCallQ: ScheduleQueries,
    ) {
        @Test
        fun `losing the group removes the person from on-call rotations`() =
            suspendTest {
                val admin = identity.principalForUser(identity.upsertSso("idp|admin", "admin@example.com", "Admin"))
                val u = identity.upsertSso("idp|u", "u@example.com", "U", setOf("sre"))
                val team = directory.teams().single()
                val s =
                    asCaller(admin) {
                        onCall.create(
                            ScheduleInput(
                                listOf(team.id),
                                "Primary",
                                rotations =
                                    listOf(
                                        ScheduleRotation(
                                            startsAt = Instant.now(),
                                            periodUnit = PeriodUnit.DAYS,
                                            participants = listOf(u.id),
                                        ),
                                    ),
                            ),
                        )
                    }
                identity.upsertSso("idp|u", "u@example.com", "U", emptySet())
                assertTrue(asCaller(admin) { onCallQ.schedule(s.id) }.participants.isEmpty())
            }
    }
