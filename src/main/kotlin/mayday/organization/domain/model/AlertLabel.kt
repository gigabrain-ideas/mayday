package mayday.organization.domain.model

import mayday.shared.domain.model.Invalid

private val ALERT_LABEL = Regex("^[a-z0-9][a-z0-9-]{0,62}$")
private val NOT_ALERT_LABEL = Regex("[^a-z0-9]+")

/** The alert label made from a team name: "Payments EU" becomes "payments-eu". */
fun alertLabelOf(name: String): String =
    name
        .lowercase()
        .replace(NOT_ALERT_LABEL, "-")
        .trim('-')
        .take(63)
        .ifEmpty { "x" }

fun validAlertLabel(label: String): String {
    if (!ALERT_LABEL.matches(label)) {
        throw Invalid(
            "The alert label '$label' must start with a lowercase letter or digit and use only lowercase letters, digits and dashes",
        )
    }
    return label
}
