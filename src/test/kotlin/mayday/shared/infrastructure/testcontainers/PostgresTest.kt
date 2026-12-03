package mayday.shared.infrastructure.testcontainers

import org.springframework.boot.testcontainers.context.ImportTestcontainers
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource

/** The Spring Boot test stores its data in [Postgres]. Each context starts on an empty database. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ImportTestcontainers(PostgresContainers::class)
@Import(CleanMigration::class)
@TestPropertySource(properties = ["spring.flyway.clean-disabled=false"])
annotation class PostgresTest
