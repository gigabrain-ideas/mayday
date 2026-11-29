package mayday.identity.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class OrgRole(val rank: Int) { VIEWER(0), MEMBER(1), ADMIN(2) }
