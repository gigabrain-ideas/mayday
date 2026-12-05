package mayday.alerting.domain.services

import mayday.shared.domain.services.Crypto
import java.util.UUID

/** The fingerprint of a signal that brings none: equal source, title, team and labels make the same alert. */
fun alertFingerprint(
    source: String,
    title: String,
    teamIds: List<UUID>,
    labels: Map<String, String>,
): String {
    val canonical =
        buildString {
            append(source)
                .append('|')
                .append(title)
                .append('|')
                .append(teamIds.sorted().joinToString(","))
            labels.toSortedMap().forEach { (k, v) -> append('|').append(k).append('=').append(v) }
        }
    return Crypto.sha256Hex(canonical).take(32)
}
