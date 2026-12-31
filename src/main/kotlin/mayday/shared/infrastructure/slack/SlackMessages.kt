package mayday.shared.infrastructure.slack

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

const val ACKNOWLEDGE = "acknowledge"
const val RESOLVE = "resolve"

/** A button. [action] comes back with [value] when a person presses it. */
data class SlackButton(
    val label: String,
    val action: String,
    val value: String,
    val primary: Boolean = false,
)

fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true

/** Text from people and monitoring tools: it cannot make a link or call a whole channel. */
fun slackEscape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

fun slackLink(
    url: String,
    label: String,
): String = "<$url|${slackTitle(label).replace("|", "¦")}>"

/** A title from a monitoring tool has no limit, but Slack refuses a section of more than 3,000 characters. */
fun slackTitle(title: String): String = slackEscape(title.take(TITLE))

private const val TITLE = 200

/** One section with [markdown], and a row of [buttons] when there are any. */
fun slackBlocks(
    markdown: String,
    buttons: List<SlackButton>,
): JsonArray =
    buildJsonArray {
        addJsonObject {
            put("type", "section")
            putJsonObject("text") {
                put("type", "mrkdwn")
                put("text", markdown)
            }
        }
        if (buttons.isNotEmpty()) {
            addJsonObject {
                put("type", "actions")
                putJsonArray("elements") { buttons.forEach { add(it.json()) } }
            }
        }
    }

private fun SlackButton.json() =
    JsonObject(
        buildMap {
            put("type", JsonPrimitive("button"))
            put("text", JsonObject(mapOf("type" to JsonPrimitive("plain_text"), "text" to JsonPrimitive(label))))
            put("action_id", JsonPrimitive(action))
            put("value", JsonPrimitive(value))
            if (primary) put("style", JsonPrimitive("primary"))
        },
    )
