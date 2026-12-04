package mayday.history.domain.model

enum class ActivityKind {
    NOTE,
    STATUS,
    SEVERITY,
    FIELD,
    ALERT,
    AGENT,
    POSTMORTEM,
    RUNBOOK,
    RESOLUTION,
    ACKNOWLEDGED,
    RUNBOOK_OPENED,
    RUNBOOK_STEP,
    TOOL_CALL,
    CODE_RUN,
    ANALYSIS,
    UI_ACTION,
    ;

    /** A caller reports these. Mayday records the others when it changes the alert or the incident. */
    val reported: Boolean get() = this in REPORTED

    companion object {
        val REPORTED = setOf(NOTE, RUNBOOK_OPENED, RUNBOOK_STEP, TOOL_CALL, CODE_RUN, ANALYSIS, UI_ACTION)
    }
}
