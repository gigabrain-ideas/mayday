package mayday.runbooks.domain.primary

import mayday.alerting.domain.model.Alert
import mayday.identity.domain.model.Principal
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookInput

/** Runbooks that teams write and approve, and that automated agents follow. */
interface Runbooks {
    suspend fun list(teamRef: String): List<Runbook>

    suspend fun get(id: String): Runbook

    /** Everyone with write access drafts runbooks, also agents. A new runbook is a DRAFT. */
    suspend fun create(input: RunbookInput): Runbook

    /** A change of an approved runbook needs a team owner and makes it a DRAFT again: a person must approve the new text. */
    suspend fun update(id: String, input: RunbookInput, expectedVersion: Long?): Runbook

    /**
     * A team owner approves the runbook for agentic use. Only a person decides: agents, delegated tokens and the system cannot.
     * [expectedVersion] is the version that the person read, so nobody approves a text that they did not see.
     */
    suspend fun approve(id: String, expectedVersion: Long): Runbook

    suspend fun revoke(id: String): Runbook

    /** The approved runbook of the alert's team that covers the alert. The most specific match wins, then the latest approval. */
    suspend fun matchFor(alert: Alert): Runbook?

    /** The runbook, when it is still approved. A change or a revoke ends the agentic use at once. */
    suspend fun approved(id: String): Runbook?
}
