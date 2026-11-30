package mayday.infrastructure.llm

import mayday.AppSettings
import mayday.infrastructure.credentials.CredentialMode
import mayday.infrastructure.credentials.CredentialSpec
import mayday.infrastructure.llm.EffectiveLlm
import mayday.infrastructure.credentials.GatewayAuth
import mayday.infrastructure.llm.LlmApi
import mayday.infrastructure.llm.LlmConfig
import mayday.infrastructure.llm.LlmInput
import mayday.infrastructure.llm.LlmView
import mayday.infrastructure.credentials.RESERVED_TOKEN_PARAMS
import mayday.infrastructure.credentials.GatewayIdentity
import mayday.infrastructure.llm.LlmSettings
import mayday.infrastructure.llm.LlmConfigRepository
import mayday.infrastructure.credentials.CredentialProviderFactory
import mayday.agents.ports.secondary.LlmProvider
import mayday.agents.domain.model.BudgetDepletedError
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmRequest
import mayday.agents.domain.model.LlmResponse
import mayday.shared.ports.secondary.SpanKind
import mayday.shared.ports.secondary.Telemetry
import mayday.agents.domain.logic.isHttpUrl
import mayday.infrastructure.llm.LlmClientFactory
import mayday.audit.domain.logic.record
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditTarget
import mayday.audit.ports.primary.AuditTrail
import mayday.identity.domain.logic.Access
import mayday.identity.domain.logic.audit
import mayday.identity.domain.model.Principal
import mayday.shared.domain.logic.SecretBox
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unavailable
import org.springframework.stereotype.Service

private val EFFORTS = setOf("low", "medium", "high", "xhigh", "max")
private val HEADER_NAME = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")

@Service
class LlmGateway(
    private val config: LlmConfigRepository,
    private val box: SecretBox,
    private val credentials: CredentialProviderFactory,
    private val clients: LlmClientFactory,
    private val pause: BudgetPause,
    private val audit: AuditTrail,
    private val telemetry: Telemetry,
    app: AppSettings,
) : LlmProvider, LlmSettings, GatewayIdentity {
    private val env = app.llm

    override suspend fun llm(by: Principal): LlmView = Access.requireRead(by).let { view(effective()) }

    override suspend fun updateLlm(by: Principal, input: LlmInput): LlmView {
        Access.requireAdmin(by)
        val cur = config.llm() ?: LlmConfig()
        requireUnmanaged(input)
        val effort = input.effort ?: cur.effort
        if (effort !in EFFORTS) throw Invalid("Effort must be low, medium, high, xhigh or max")
        val provider = input.provider?.let { LlmApi.of(it).id } ?: cur.provider
        val baseUrl = input.baseUrl?.trim() ?: cur.baseUrl
        if (baseUrl.isNotEmpty()) requireHttpUrl(baseUrl, "The base URL")
        val tokenUrl = input.tokenUrl?.trim() ?: cur.tokenUrl
        if (tokenUrl.isNotEmpty()) requireHttpUrl(tokenUrl, "The token URL")
        val issuer = input.issuer?.trim() ?: cur.issuer
        if (issuer.isNotEmpty()) requireHttpUrl(issuer, "The issuer")
        val headers = input.headers?.mapKeys { it.key.trim() }?.filterKeys { it.isNotEmpty() } ?: cur.headers
        headers.keys.forEach { if (!HEADER_NAME.matches(it)) throw Invalid("'$it' is not a valid header name") }
        val next = cur.copy(
            provider = provider,
            model = input.model?.trim()?.ifEmpty { null } ?: cur.model,
            apiKeySealed = sealed(input.apiKey, cur.apiKeySealed),
            baseUrl = baseUrl,
            effort = effort,
            enabled = input.enabled ?: cur.enabled,
            authStyle = input.authStyle ?: cur.authStyle,
            credential = input.credential ?: cur.credential,
            tokenUrl = tokenUrl,
            issuer = issuer,
            grant = input.grant ?: cur.grant,
            clientAuth = input.clientAuth ?: cur.clientAuth,
            clientId = input.clientId?.trim() ?: cur.clientId,
            clientSecretSealed = sealed(input.clientSecret, cur.clientSecretSealed),
            assertionFile = input.assertionFile?.trim() ?: cur.assertionFile,
            tokenFile = input.tokenFile?.trim() ?: cur.tokenFile,
            scope = input.scope?.trim() ?: cur.scope,
            tokenParams = input.tokenParams?.let(::tokenParams) ?: cur.tokenParams,
            headers = headers,
        )
        config.saveLlm(next)
        audit.record(AuditCategory.CONFIGURATION, "llm.updated", by.audit(), AuditTarget("llm", "internal"), buildMap {
            put("fields", input.changedFields.joinToString(","))
            put("provider", next.provider); put("enabled", next.enabled.toString()); put("credential", next.credential.name)
        })
        pause.end()
        return view(merge(next))
    }

    override suspend fun gatewayAuth(): GatewayAuth {
        val e = effective()
        val c = e.config
        val provider = if (c.credential == CredentialMode.NONE) null else credentials.create(spec(e))
        return GatewayAuth(c.effectiveAuthStyle, provider, c.headers)
    }

    /** The stored settings with the environment applied. */
    suspend fun effective(): EffectiveLlm = merge(config.llm() ?: LlmConfig())

    /** Null when the provider is enabled, has a complete credential and no budget pause runs. */
    override suspend fun unavailable(): String? {
        if (!ready(effective())) return "The LLM provider is disabled or has no credential."
        return pause.current()?.let { "The AI gateway budget of the agent is used up. Try again after ${it.until}." }
    }

    /** One chat call. HTTP 429 starts the budget pause, and the domain receives [BudgetDepletedError]. */
    override suspend fun complete(request: LlmRequest): LlmResponse {
        unavailable()?.let { throw Unavailable(it) }
        val c = effective().config
        val client = clients.create(c, gatewayAuth())
        return telemetry.span(if (c.model.isBlank()) "chat" else "chat ${c.model}", mapOf(
            "gen_ai.operation.name" to "chat", "gen_ai.provider.name" to c.provider, "gen_ai.request.model" to c.model, "mayday.agent.tools" to request.tools.size,
        ), SpanKind.CLIENT) { span ->
            val done = try {
                client.complete(request)
            } catch (e: BudgetExhausted) {
                val paused = pause.start(e)
                throw BudgetDepletedError(paused.until, paused.reason)
            }
            span.set("gen_ai.response.model", done.model.ifEmpty { null })
            span.set("gen_ai.response.finish_reasons", listOf(done.response.stopReason.name.lowercase()))
            span.set("gen_ai.usage.input_tokens", done.usage.inputTokens)
            span.set("gen_ai.usage.output_tokens", done.usage.outputTokens)
            if (telemetry.captureContent) {
                done.response.message.blocks.filterIsInstance<LlmBlock.Text>().forEach { span.event("gen_ai.choice", mapOf("text" to it.text.take(8000))) }
            }
            done.response
        }
    }

    private fun requireUnmanaged(input: LlmInput) {
        val managed = env.managedFields.toSet()
        val given = mapOf(
            "provider" to input.provider, "model" to input.model, "apiKey" to input.apiKey, "baseUrl" to input.baseUrl,
            "effort" to input.effort, "enabled" to input.enabled, "authStyle" to input.authStyle, "credential" to input.credential,
            "tokenUrl" to input.tokenUrl, "issuer" to input.issuer, "grant" to input.grant, "clientAuth" to input.clientAuth,
            "tokenParams" to input.tokenParams, "clientId" to input.clientId, "clientSecret" to input.clientSecret,
            "assertionFile" to input.assertionFile, "tokenFile" to input.tokenFile, "scope" to input.scope, "headers" to input.headers,
        )
        given.entries.firstOrNull { (field, value) -> value != null && field in managed }
            ?.let { throw Invalid("'${it.key}' is set by the environment and cannot be changed here") }
    }

    private fun merge(c: LlmConfig): EffectiveLlm {
        val e = env
        val merged = c.copy(
            provider = e.provider ?: c.provider,
            model = e.model ?: c.model,
            baseUrl = e.baseUrl ?: c.baseUrl,
            effort = e.effort ?: c.effort,
            enabled = e.enabled ?: c.enabled,
            authStyle = e.authStyle ?: c.authStyle,
            credential = e.credential ?: c.credential,
            tokenUrl = e.tokenUrl ?: c.tokenUrl,
            issuer = e.issuer ?: c.issuer,
            grant = e.grant ?: c.grant,
            clientAuth = e.clientAuth ?: c.clientAuth,
            clientId = e.clientId ?: c.clientId,
            assertionFile = e.assertionFile ?: c.assertionFile,
            tokenFile = e.tokenFile ?: c.tokenFile,
            scope = e.scope ?: c.scope,
            tokenParams = e.tokenParams ?: c.tokenParams,
            headers = e.headers ?: c.headers,
        )
        val apiKey = e.apiKey ?: if (c.apiKeySealed.isNotEmpty()) box.open(c.apiKeySealed) else ""
        val clientSecret = e.clientSecret ?: if (c.clientSecretSealed.isNotEmpty()) box.open(c.clientSecretSealed) else ""
        return EffectiveLlm(merged, apiKey, clientSecret, e.managedFields)
    }

    private fun view(e: EffectiveLlm): LlmView {
        val c = e.config
        val p = pause.current()
        return LlmView(
            provider = c.provider, model = c.model, baseUrl = c.baseUrl, effort = c.effort, enabled = c.enabled,
            hasApiKey = e.apiKey.isNotEmpty(), ready = ready(e),
            authStyle = c.effectiveAuthStyle, credential = c.credential, tokenUrl = c.tokenUrl,
            issuer = c.issuer, grant = c.grant, clientAuth = c.clientAuth, clientId = c.clientId,
            hasClientSecret = e.clientSecret.isNotEmpty(), assertionFile = c.assertionFile, tokenFile = c.tokenFile, scope = c.scope,
            tokenParams = c.tokenParams, headers = c.headers, managedFields = e.managed,
            pausedUntil = p?.until, pauseReason = p?.reason.orEmpty(),
        )
    }

    private fun sealed(input: String?, cur: String) = when {
        input == null -> cur
        input.isBlank() -> ""
        else -> box.seal(input.trim())
    }

    private fun tokenParams(input: Map<String, String>): Map<String, String> {
        val params = input.mapKeys { it.key.trim() }.filterKeys { it.isNotEmpty() }
        params.keys.forEach { if (it.lowercase() in RESERVED_TOKEN_PARAMS) throw Invalid("The token parameter '$it' is set by Mayday") }
        return params
    }

    private fun requireHttpUrl(url: String, what: String) {
        if (!isHttpUrl(url)) throw Invalid("$what must be an http(s) URL")
    }

    private fun ready(e: EffectiveLlm): Boolean = e.config.enabled && spec(e).complete

    private fun spec(e: EffectiveLlm): CredentialSpec {
        val c = e.config
        return CredentialSpec(
            mode = c.credential,
            staticSecret = e.apiKey,
            tokenUrl = c.tokenUrl,
            issuer = c.issuer,
            grant = c.grant,
            clientAuth = c.clientAuth,
            clientId = c.clientId,
            clientSecret = e.clientSecret,
            assertionFile = c.assertionFile,
            tokenFile = c.tokenFile,
            scope = c.scope,
            tokenParams = c.tokenParams,
        )
    }
}
