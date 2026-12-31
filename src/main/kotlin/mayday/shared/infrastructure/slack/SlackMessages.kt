package mayday.shared.infrastructure.slack

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.shared.infrastructure.chat.ChatButton
import mayday.shared.infrastructure.chat.TITLE_LENGTH

/** Text from people and monitoring tools: it cannot make a link or call a whole channel. */
fun slackEscape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

fun slackLink(
    url: String,
    label: String,
): String = "<$url|${slackTitle(label).replace("|", "¦")}>"

/** Slack refuses a section of more than 3,000 characters. */
fun slackTitle(title: String): String = slackEscape(title.take(TITLE_LENGTH))

/** One section with [markdown], and a row of [buttons] when there are any. */
fun slackBlocks(
    markdown: String,
    buttons: List<ChatButton>,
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

private fun ChatButton.json() =
    JsonObject(
        buildMap {
            put("type", JsonPrimitive("button"))
            put("text", JsonObject(mapOf("type" to JsonPrimitive("plain_text"), "text" to JsonPrimitive(label))))
            put("action_id", JsonPrimitive(action))
            put("value", JsonPrimitive(value))
            if (primary) put("style", JsonPrimitive("primary"))
        },
    )
