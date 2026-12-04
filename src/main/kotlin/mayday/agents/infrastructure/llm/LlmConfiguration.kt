package mayday.agents.infrastructure.llm

import mayday.MaydayProperties
import mayday.agents.domain.secondary.inmemory.FakeLlm
import mayday.agents.infrastructure.llm.LlmClientFactory
import mayday.shared.domain.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.logging.Logger

@Configuration(proxyBeanMethods = false)
class LlmConfiguration {
    /** MAYDAY_LLM_FAKE replaces every provider with [FakeLlm]. Only for local runs and tests. */
    @Bean
    fun llmProviders(
        props: MaydayProperties,
        telemetry: Telemetry,
    ): LlmClientFactory =
        props.llm.fakeLlm()?.also {
            Logger.getLogger("mayday").warning("MAYDAY_LLM_FAKE=${props.llm.fake}: agents use a fake LLM. Only for local runs and tests.")
        }
            ?: LlmProviders(telemetry)
}
