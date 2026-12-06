package mayday.organization.domain.secondary.inmemory

import mayday.Resettable
import mayday.organization.domain.model.User
import mayday.organization.domain.secondary.UserRepository
import mayday.shared.domain.model.Unavailable
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.TestComponent
import java.util.UUID

/** Makes the user store unavailable while [down] is set, like a database outage. It wraps the store under the identity cache. */
@TestComponent
class UserStoreOutage :
    BeanPostProcessor,
    Resettable {
    @Volatile var down = false

    override fun reset() {
        down = false
    }

    override fun postProcessAfterInitialization(
        bean: Any,
        beanName: String,
    ): Any =
        if (beanName != "userRepository" || bean !is UserRepository) {
            bean
        } else {
            object : UserRepository by bean {
                override suspend fun get(id: UUID): User? =
                    if (down) throw Unavailable("The database is busy. Try again.") else bean.get(id)

                override suspend fun byExternalId(externalId: String): User? =
                    if (down) throw Unavailable("The database is busy. Try again.") else bean.byExternalId(externalId)
            }
        }
}
