package mayday.identity.domain.model

/** The bearer token that proved a principal. Identity passes it on to delegate and never reads it. */
@JvmInline
value class Credential(val token: String) {
    override fun toString() = "Credential(***)"
}
