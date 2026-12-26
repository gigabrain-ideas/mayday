package mayday.shared.domain.model

/** The key that people use for an incident, for example INC-42. The [number] alone identifies the incident, also after the prefix setting changes. */
data class IncidentKey(
    val prefix: String,
    val number: Long,
) {
    override fun toString() = "$prefix-$number"

    companion object {
        /** 1-16 letters or digits of any script. */
        fun isPrefix(text: String) = text.length in 1..16 && text.all { it.isLetterOrDigit() }

        /** Null when [text] is not a key. */
        fun parse(text: String): IncidentKey? {
            val prefix = text.substringBeforeLast('-', "")
            val digits = text.substringAfterLast('-')
            if (!isPrefix(prefix) || digits.any { it !in '0'..'9' }) return null
            return digits.toLongOrNull()?.let { IncidentKey(prefix, it) }
        }
    }
}
