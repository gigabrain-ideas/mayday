package mayday.policy.domain.secondary

import mayday.policy.domain.model.SettingValue

interface SettingRepository {
    suspend fun all(): List<SettingValue>

    suspend fun save(value: SettingValue)

    suspend fun delete(id: String)
}
