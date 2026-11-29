package mayday.infrastructure.postgres

import org.springframework.boot.autoconfigure.condition.AnyNestedCondition
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.autoconfigure.condition.NoneNestedConditions
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.context.annotation.ConfigurationCondition.ConfigurationPhase

/** MAYDAY_DATABASE_URL is set, or Spring Boot has JDBC connection details (for example from a service connection). */
class DatabaseConfigured : AnyNestedCondition(ConfigurationPhase.REGISTER_BEAN) {
    @ConditionalOnExpression("'\${mayday.database.url:}' != ''")
    class DatabaseUrl

    @ConditionalOnBean(JdbcConnectionDetails::class)
    class ConnectionDetails
}

/** Neither MAYDAY_DATABASE_URL nor JDBC connection details: the memory adapter stores the data. */
class NoDatabaseConfigured : NoneNestedConditions(ConfigurationPhase.REGISTER_BEAN) {
    @ConditionalOnExpression("'\${mayday.database.url:}' != ''")
    class DatabaseUrl

    @ConditionalOnBean(JdbcConnectionDetails::class)
    class ConnectionDetails
}
