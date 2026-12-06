package mayday.shared.infrastructure.testcontainers

import org.springframework.test.context.ContextCustomizerFactories
import org.springframework.test.context.TestPropertySource

/** The Spring Boot test stores its data in a new schema of [Postgres]. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ContextCustomizerFactories(PostgresSchema::class)
@TestPropertySource(properties = ["spring.flyway.clean-disabled=false"])
annotation class PostgresTest
