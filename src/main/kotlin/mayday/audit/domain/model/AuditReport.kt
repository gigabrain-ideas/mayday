package mayday.audit.domain.model

/** The result of a check of an exported stream. [instances] gives the sequence range of each chain. */
data class AuditReport(
    val records: Int,
    val instances: Map<String, LongRange>,
    val problems: List<AuditProblem>,
    val unreadable: Int,
) {
    val ok get() = problems.isEmpty() && unreadable == 0
}

data class AuditProblem(
    val instance: String,
    val seq: Long,
    val problem: String,
)
