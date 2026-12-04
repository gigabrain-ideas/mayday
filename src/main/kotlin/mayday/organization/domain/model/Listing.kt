package mayday.organization.domain.model

data class Listing<T>(val items: List<T>, val total: Long)
