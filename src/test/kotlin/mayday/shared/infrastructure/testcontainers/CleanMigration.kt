package mayday.shared.infrastructure.testcontainers

import org.flywaydb.core.Flyway
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy
import org.springframework.boot.test.context.TestComponent

/** Each context starts on an empty, freshly migrated database. */
@TestComponent
class CleanMigration : FlywayMigrationStrategy {
    override fun migrate(flyway: Flyway) {
        flyway.clean()
        flyway.migrate()
    }
}
