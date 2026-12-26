package mayday.oncall.infrastructure.paging

import mayday.MaydayProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Escalation pages go to MAYDAY_PAGING_WEBHOOK_URL. With no URL, Mayday records the pages and sends none. */
@Configuration(proxyBeanMethods = false)
class PagingConfiguration {
    @Bean
    @ConditionalOnExpression("!'\${mayday.paging.webhook-url:}'.isBlank()")
    fun webhookPager(props: MaydayProperties) =
        with(props.paging) {
            WebhookPager(
                webhookUrl.trim(),
                props.baseUrl,
                webhookSecret,
                webhookHeaders
                    .takeIf {
                        it.isNotBlank()
                    }?.let { MaydayProperties.parsePairs(it, "MAYDAY_PAGING_WEBHOOK_HEADERS") }
                    .orEmpty(),
            )
        }
}
