package mayday.shared.infrastructure.msteams

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.shared.infrastructure.chat.ChatButton

/**
 * A message with one card: each of [lines] as a paragraph, the first one bold, then the [buttons] and a button that opens [link].
 * The lines are text runs, where Markdown has no effect: a title from a monitoring tool cannot make a link. [summary] is the text of the
 * notification on the phone.
 */
fun msTeamsMessage(
    summary: String,
    lines: List<String>,
    link: String? = null,
    buttons: List<ChatButton> = emptyList(),
): JsonObject =
    buildJsonObject {
        put("type", "message")
        put("summary", summary)
        putJsonArray("attachments") {
            addJsonObject {
                put("contentType", "application/vnd.microsoft.card.adaptive")
                putJsonObject("content") {
                    put("type", "AdaptiveCard")
                    put("version", "1.4")
                    putJsonArray("body") {
                        lines.forEachIndexed { i, line ->
                            addJsonObject {
                                put("type", "RichTextBlock")
                                putJsonArray("inlines") {
                                    addJsonObject {
                                        put("type", "TextRun")
                                        put("text", line)
                                        if (i == 0) put("weight", "Bolder")
                                    }
                                }
                            }
                        }
                    }
                    putJsonArray("actions") {
                        buttons.forEach { button ->
                            addJsonObject {
                                put("type", "Action.Execute")
                                put("title", button.label)
                                put("verb", button.action)
                                putJsonObject("data") { put("value", button.value) }
                                if (button.primary) put("style", "positive")
                            }
                        }
                        link?.let {
                            addJsonObject {
                                put("type", "Action.OpenUrl")
                                put("title", "Open in Mayday")
                                put("url", it)
                            }
                        }
                    }
                }
            }
        }
    }
