package mayday.shared.application

import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.primary.IncidentQueries
import mayday.shared.domain.model.Ids
import java.util.UUID

private val KEY = Regex("([A-Za-z][A-Za-z0-9]*)-(\\d+)")

/** The number in an incident key (INC-42) or a plain number (42). */
private fun numberOf(ref: String) =
    KEY
        .matchEntire(ref)
        ?.groupValues
        ?.get(2)
        ?.toLongOrNull() ?: ref.toLongOrNull()

/** The id of an incident that callers name by its key (INC-42), its number (42) or its id. */
suspend fun IncidentQueries.idOf(ref: String): UUID = numberOf(ref)?.let { byNumber(it).id } ?: Ids.of(ref, "incident reference")

/** The incident that callers name by its key (INC-42), its number (42) or its id. */
suspend fun IncidentQueries.byRef(ref: String): Incident = numberOf(ref)?.let { byNumber(it) } ?: get(Ids.of(ref, "incident reference"))
