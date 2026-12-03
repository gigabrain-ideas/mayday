package mayday.shared.infrastructure.testcontainers

import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.postgresql.PostgreSQLContainer

/** The PostgreSQL that Spring Boot starts and stops with a [PostgresTest] context and connects as a service connection. */
object PostgresContainers {
    @JvmField
    @ServiceConnection
    val postgres: PostgreSQLContainer = PostgreSQLContainer(Postgres.IMAGE)
}
