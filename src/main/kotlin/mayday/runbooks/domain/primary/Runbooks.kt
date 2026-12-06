package mayday.runbooks.domain.primary

import mayday.alerting.domain.model.Alert
import mayday.organization.domain.model.Principal
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookInput
import java.util.UUID

/** Runbooks that teams write and approve, and that automated agents follow. */
interface Runbooks {
    /** Everyone with write access drafts runbooks, also agents. A new runbook is a DRAFT. */
    suspend fun create(input: RunbookInput): Runbook

    /** A change of an approved runbook needs an admin of the proposing team and makes it a DRAFT again: people must approve the new text. */
    suspend fun update(
        id: UUID,
        input: RunbookInput,
        expectedVersion: Long?,
    ): Runbook

    /**
     * One approval of the text: an admin of the proposing team, or a member of the team that last amended it. With both, the runbook is approved
     * for agentic use. Only a person decides: agents, delegated tokens and the system cannot.
     * [expectedVersion] is the version that the person read, so nobody approves a text that they did not see.
     */
    suspend fun approve(
        id: UUID,
        expectedVersion: Long,
    ): Runbook

    suspend fun revoke(id: UUID): Runbook

    /** The approved runbook of the alert's team that covers the alert. The most specific match wins, then the latest approval. */
    suspend fun matchFor(alert: Alert): Runbook?

    /** The runbook, when it is still approved. A change or a revoke ends the agentic use at once. */
    suspend fun approved(id: UUID): Runbook?
}
