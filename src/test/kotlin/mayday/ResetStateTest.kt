package mayday

import org.springframework.aop.support.AopUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ConfigurableApplicationContext
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The test context stays cached, so a bean that keeps state carries it from one test into the next.
 * Each such bean is reset by [ResetState] or needs no reset, with the reason here. A new one fails this test until it is in one of the two.
 */
@ComponentTest
class ResetStateTest {
    @Autowired lateinit var context: ConfigurableApplicationContext

    @Test
    fun `each Mayday bean that keeps state between tests is reset before each test or names why it needs no reset`() {
        assertEquals(emptyList(), statefulBeans() - RESET - NO_RESET.keys)
    }

    private fun statefulBeans(): List<String> {
        val factory = context.beanFactory
        return factory.beanDefinitionNames
            .filter { factory.getBeanDefinition(it).run { isSingleton && !isAbstract } }
            .map { AopUtils.getTargetClass(context.getBean(it)) }
            .filter { it.name.startsWith("mayday.") && !Resettable::class.java.isAssignableFrom(it) }
            .filter { cls -> fieldsOf(cls).any(::holdsState) }
            .map { it.simpleName }
            .sorted()
    }

    private fun fieldsOf(cls: Class<*>) =
        generateSequence(cls) { it.superclass }.takeWhile { it.name.startsWith("mayday.") }.flatMap { it.declaredFields.asSequence() }

    private fun holdsState(f: Field) =
        !Modifier.isStatic(f.modifiers) &&
            (
                !Modifier.isFinal(f.modifiers) ||
                    MUTABLE.any { it.isAssignableFrom(f.type) } ||
                    f.type.packageName == "java.util.concurrent.atomic" ||
                    f.type.packageName == "kotlinx.coroutines.channels"
            )

    private companion object {
        val MUTABLE = listOf(java.util.Map::class.java, java.util.Collection::class.java)

        /** What [ResetState] puts back before each test. */
        val RESET = listOf("AuditLog", "BackgroundWork", "BudgetPause", "BufferedAuditDelivery", "MemoryStore", "PolicyService")

        val NO_RESET =
            mapOf(
                "AppSettings" to "the admin emails come from the configuration and do not change",
                "LlmEnvironment" to "the values come from the configuration and do not change",
                "IdentityService" to "the bootstrap admins come from the configuration and do not change",
                "ProvisioningService" to "the bootstrap admins come from the configuration and do not change",
                "MaydayTools" to "the tool catalog is built once and does not change",
                "ToolCallService" to "the list of tool catalogs comes from the configuration and does not change",
                "EscalationService" to "the list of page channels comes from the configuration and does not change",
                "EventGrpc" to "each stream removes its entries when it ends, and each test closes its streams",
                "McpGateway" to "its entries are keyed by MCP server id, and each test registers new servers",
                "Credentials" to "a provider is keyed by its credential spec and reads its file again when the file changes",
            )
    }
}
