package mayday.shared.infrastructure.testcontainers

import org.springframework.boot.test.util.TestPropertyValues
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.test.context.ContextConfigurationAttributes
import org.springframework.test.context.ContextCustomizer
import org.springframework.test.context.ContextCustomizerFactory
import org.springframework.test.context.MergedContextConfiguration
import org.springframework.test.context.TestContextAnnotationUtils

/** Points a [PostgresTest] context at a new schema of [Postgres]. The container runs for the whole test run, so no context stops it for another. */
class PostgresSchema : ContextCustomizerFactory {
    override fun createContextCustomizer(
        testClass: Class<*>,
        configAttributes: List<ContextConfigurationAttributes>,
    ): ContextCustomizer? = if (TestContextAnnotationUtils.hasAnnotation(testClass, PostgresTest::class.java)) NewSchema else null

    private object NewSchema : ContextCustomizer {
        override fun customizeContext(
            context: ConfigurableApplicationContext,
            mergedConfig: MergedContextConfiguration,
        ) {
            val (schema, url) = Postgres.newSchema()
            TestPropertyValues
                .of(
                    "spring.flyway.schemas=$schema",
                    "mayday.database.url=$url",
                    "mayday.database.user=${Postgres.username}",
                    "mayday.database.password=${Postgres.password}",
                ).applyTo(context.environment)
        }
    }
}
