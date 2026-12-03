package mayday.policy.domain.secondary

/** A context that reacts when an organization-level setting changes on this instance. */
interface OrgSettingListener {
    suspend fun orgSettingChanged(key: String)
}
