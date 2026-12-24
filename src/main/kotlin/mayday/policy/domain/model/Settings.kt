package mayday.policy.domain.model

import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Invalid
import java.time.Instant
import java.util.UUID

enum class Scope { ORG, PROJECT, TEAM }

enum class Enforcement { NONE, MINIMUM, LOCKED }

enum class SettingType { BOOL, INT, SEVERITY, STRING }

/** Which direction of a value is stricter. MINIMUM enforcement lets lower scopes move only in that direction. */
enum class Strictness { HIGHER, LOWER, TRUE, FALSE, NONE }

data class SettingDef(
    val key: String,
    val label: String,
    val description: String,
    val type: SettingType,
    val default: String,
    val scopes: Set<Scope>,
    val strictness: Strictness,
    val min: Int? = null,
    val max: Int? = null,
)

object Keys {
    const val POSTMORTEM_MIN_SEVERITY = "postmortem.required_min_severity"
    const val POSTMORTEM_DUE_DAYS = "postmortem.due_days"
    const val ALERT_AUTO_INCIDENT_SEVERITY = "alerts.auto_incident_min_severity"
    const val ALERT_DEDUP_MINUTES = "alerts.dedup_window_minutes"
    const val AGENT_AUTO_ANALYSIS = "agents.auto_analysis"
    const val AGENT_AUTO_REMEDIATION = "agents.auto_remediation"
    const val AGENT_PATCH_APPROVAL = "agents.patch_requires_approval"
    const val TIMELINE_AUTO = "timeline.auto_populate"
    const val MCP_WRITE = "mcp.write_enabled"
    const val AGENT_EXCHANGE_ADMIN = "agents.exchange_admin"
    const val INCIDENT_PREFIX = "incident.key_prefix"
    const val ESCALATION_MIN_SEVERITY = "escalation.page_min_severity"
    const val ESCALATION_MAX_ACK_MINUTES = "escalation.max_ack_minutes"
}

/** "NONE" disables a severity threshold. */
const val SEVERITY_NONE = "NONE"

object SettingCatalog {
    private val all3 = setOf(Scope.ORG, Scope.PROJECT, Scope.TEAM)

    val defs: List<SettingDef> =
        listOf(
            SettingDef(
                Keys.POSTMORTEM_MIN_SEVERITY,
                "Postmortem required from severity",
                "A postmortem is mandatory for incidents of this severity or worse. NONE makes postmortems optional.",
                SettingType.SEVERITY,
                "SEV2",
                all3,
                Strictness.HIGHER,
            ),
            SettingDef(
                Keys.POSTMORTEM_DUE_DAYS,
                "Postmortem due (days)",
                "Number of days after resolution until a mandatory postmortem is due.",
                SettingType.INT,
                "7",
                all3,
                Strictness.LOWER,
                1,
                90,
            ),
            SettingDef(
                Keys.ALERT_AUTO_INCIDENT_SEVERITY,
                "Open incident from alert severity",
                "A firing alert of this severity or worse opens an incident. NONE turns this off.",
                SettingType.SEVERITY,
                "SEV2",
                all3,
                Strictness.HIGHER,
            ),
            SettingDef(
                Keys.ALERT_DEDUP_MINUTES,
                "Alert deduplication window (minutes)",
                "A resolved alert that fires again inside this window reopens instead of creating a new alert.",
                SettingType.INT,
                "60",
                all3,
                Strictness.NONE,
                1,
                10080,
            ),
            SettingDef(
                Keys.AGENT_AUTO_ANALYSIS,
                "Automatic agent analysis",
                "Agents with an alert or incident trigger start an analysis without a human.",
                SettingType.BOOL,
                "true",
                all3,
                Strictness.NONE,
            ),
            SettingDef(
                Keys.AGENT_AUTO_REMEDIATION,
                "Automatic agent remediation",
                "Agents can try a correction without a human. Keep this off unless the remediation is safe to repeat.",
                SettingType.BOOL,
                "false",
                all3,
                Strictness.FALSE,
            ),
            SettingDef(
                Keys.AGENT_PATCH_APPROVAL,
                "Patches require approval",
                "A patch or bugfix from an agent needs human approval before it is applied.",
                SettingType.BOOL,
                "true",
                all3,
                Strictness.TRUE,
            ),
            SettingDef(
                Keys.TIMELINE_AUTO,
                "Automatic timeline",
                "The internal agent adds alert updates and findings to the incident timeline.",
                SettingType.BOOL,
                "true",
                all3,
                Strictness.NONE,
            ),
            SettingDef(
                Keys.MCP_WRITE,
                "MCP write access",
                "External agents can change incidents and alerts through the MCP server. Read access is always on.",
                SettingType.BOOL,
                "false",
                all3,
                Strictness.FALSE,
            ),
            SettingDef(
                Keys.AGENT_EXCHANGE_ADMIN,
                "Admin rights through token exchange",
                "Administrators can allow agents to keep their admin scope when the agent exchanges their token (RFC 8693). Each administrator must also turn it on for themselves.",
                SettingType.BOOL,
                "false",
                setOf(Scope.ORG),
                Strictness.FALSE,
            ),
            SettingDef(
                Keys.INCIDENT_PREFIX,
                "Incident key prefix",
                "The prefix of incident identifiers, for example INC in INC-42.",
                SettingType.STRING,
                "INC",
                setOf(Scope.ORG),
                Strictness.NONE,
            ),
            SettingDef(
                Keys.ESCALATION_MIN_SEVERITY,
                "Page from alert severity",
                "A firing alert of this severity or worse pages the team through its default escalation policy. NONE turns paging off.",
                SettingType.SEVERITY,
                "SEV3",
                all3,
                Strictness.HIGHER,
            ),
            SettingDef(
                Keys.ESCALATION_MAX_ACK_MINUTES,
                "Longest escalation delay (minutes)",
                "The longest time that a level of an escalation policy can wait for an acknowledgement before the next level is paged.",
                SettingType.INT,
                "30",
                all3,
                Strictness.LOWER,
                1,
                1440,
            ),
        )

    private val byKey = defs.associateBy { it.key }

    fun def(key: String) = byKey[key] ?: throw Invalid("Unknown setting '$key'")
}

const val ORG_ID = "org"

/** The key of a setting value: one per scope, scope id and setting. */
fun settingId(
    scope: Scope,
    scopeId: UUID?,
    key: String,
) = "${scope.name}:${scopeId ?: ORG_ID}:$key"

data class SettingValue(
    val scope: Scope,
    val scopeId: UUID?,
    val key: String,
    val value: String,
    val enforcement: Enforcement = Enforcement.NONE,
    val exception: Boolean = false,
    val updatedBy: Actor,
    val updatedAt: Instant,
) {
    val id: String get() = settingId(scope, scopeId, key)
}

enum class ChangeRequestStatus { PENDING, APPROVED, REJECTED }

data class ChangeRequest(
    val id: UUID,
    val scope: Scope,
    val scopeId: UUID?,
    val key: String,
    val proposedValue: String,
    val reason: String,
    val status: ChangeRequestStatus = ChangeRequestStatus.PENDING,
    val requestedBy: Actor,
    val createdAt: Instant,
    val decidedBy: Actor? = null,
    val decidedAt: Instant? = null,
    val decisionNote: String = "",
)

data class EffectiveSetting(
    val key: String,
    val value: String,
    val source: Scope?,
    val enforcedBy: Scope? = null,
    val enforcement: Enforcement = Enforcement.NONE,
    val enforcedValue: String? = null,
)

/** What the caller can do with a setting at one level. */
data class SettingPermissions(
    val editable: Boolean,
    val resettable: Boolean,
    val requestable: Boolean,
)

class SettingLocked(
    message: String,
) : DomainException("locked", message)
