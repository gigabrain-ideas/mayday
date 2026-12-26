package mayday

import mayday.agents.domain.model.LlmEnvironment
import mayday.audit.application.cli.AuditVerify
import mayday.audit.domain.model.AuditSettings
import mayday.audit.domain.services.AuditChain
import mayday.audit.infrastructure.JsonAuditRecordCodec
import mayday.organization.domain.model.GroupSyncSettings
import mayday.shared.application.sidecar.TokenProxy
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.context.TypeExcludeFilter
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.ComponentScan.Filter
import org.springframework.context.annotation.FilterType
import kotlin.system.exitProcess

const val VERSION = "0.1.0"

/** Settings that the bounded contexts need. The Spring adapter fills them from the environment. */
data class AppSettings(
    val publicUrl: String = "http://localhost:8080",
    val secretKey: String = "",
    val adminEmails: Set<String> = emptySet(),
    val llm: LlmEnvironment = LlmEnvironment(),
    val groups: GroupSyncSettings = GroupSyncSettings(),
    val audit: AuditSettings,
    /** MAYDAY_AUDIT_KEY. Empty: derived from [secretKey]. */
    val auditKey: String = "",
) {
    fun signingKey(): String = secretKey.ifEmpty { "insecure-development-key-change-me" }
}

@SpringBootConfiguration
@EnableAutoConfiguration
@ComponentScan(
    excludeFilters = [
        Filter(
            type = FilterType.CUSTOM,
            classes = [TypeExcludeFilter::class],
        ), Filter(type = FilterType.CUSTOM, classes = [AutoConfigurationExcludeFilter::class]),
    ],
)
@ConfigurationPropertiesScan
class App

fun main(args: Array<String>) {
    if (args.firstOrNull() == "token-proxy") return TokenProxy.main(args.drop(1).toTypedArray())
    if (args.firstOrNull() == "audit-verify") {
        val verify = AuditVerify(AuditChain(JsonAuditRecordCodec()))
        exitProcess(verify.main(args.drop(1).toTypedArray()))
    }
    runApplication<App>(*args)
}
