package mayday.incidents.domain.model

import java.util.UUID

data class RaisedAlert(
    val alertId: UUID,
    val note: String,
)
