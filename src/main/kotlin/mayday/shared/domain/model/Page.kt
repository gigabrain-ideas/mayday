package mayday.shared.domain.model

/** One page of a list: [nextCursor] for keyset paging, [total] for offset paging (SCIM). */
data class Page<T>(
    val items: List<T>,
    val nextCursor: String? = null,
    val total: Long? = null,
)
