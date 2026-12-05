package mayday.policy.domain.secondary

import mayday.policy.domain.model.SettingValue
import java.util.UUID

interface SettingRepository {
    suspend fun all(): List<SettingValue>

    suspend fun save(value: SettingValue)

    suspend fun delete(value: SettingValue)
}
