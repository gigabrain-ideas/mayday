package mayday.shared.infrastructure.chat

import java.util.UUID

const val ACKNOWLEDGE = "acknowledge"
const val RESOLVE = "resolve"

/** A title from a monitoring tool has no limit, but a chat message has one. */
const val TITLE_LENGTH = 200

/** A button under a message. [action] comes back with [value] when a person presses it. */
data class ChatButton(
    val label: String,
    val action: String,
    val value: String,
    val primary: Boolean = false,
)

fun acknowledgeButton(alertId: UUID) = ChatButton("Acknowledge", ACKNOWLEDGE, alertId.toString(), primary = true)

fun resolveButton(alertId: UUID) = ChatButton("Resolve", RESOLVE, alertId.toString())
