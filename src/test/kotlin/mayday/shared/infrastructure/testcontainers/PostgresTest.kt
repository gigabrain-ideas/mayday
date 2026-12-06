package mayday.shared.infrastructure.testcontainers

import org.springframework.test.context.ContextCustomizerFactories

/** The Spring Boot test stores its data in a new schema of [Postgres]. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ContextCustomizerFactories(PostgresSchema::class)
annotation class PostgresTest
