package mayday.shared.domain.model

import java.util.UUID

enum class ActorKind { USER, AGENT, SYSTEM, INTEGRATION }

/** Who did something: a person, an agent, Mayday itself or a monitoring source, or an integration named by its OAuth client. */
sealed interface Actor {
    val kind: ActorKind
    val name: String

    /** The id of a person or an agent, else the source or the OAuth client. */
    val ref: String

    /** The id of a person or an agent. */
    val id: UUID? get() = null

    /** The person behind an agent. */
    val onBehalfOf: UUID? get() = null

    /** An agent with no person behind it. It may act, but its acknowledgement keeps a human in the loop: paging goes on. */
    val automated: Boolean get() = this is Agent && onBehalfOf == null

    data class User(
        override val id: UUID,
        override val name: String,
    ) : Actor {
        override val kind get() = ActorKind.USER
        override val ref get() = id.toString()
    }

    data class Agent(
        override val id: UUID,
        override val name: String,
        override val onBehalfOf: UUID? = null,
    ) : Actor {
        override val kind get() = ActorKind.AGENT
        override val ref get() = id.toString()
    }

    /** Mayday itself ([system]) or a monitoring source, for example "prometheus". */
    data class System(
        override val ref: String,
        override val name: String,
    ) : Actor {
        override val kind get() = ActorKind.SYSTEM
    }

    data class Integration(
        val client: String,
        override val name: String = client,
    ) : Actor {
        override val kind get() = ActorKind.INTEGRATION
        override val ref get() = client
    }

    companion object {
        val system = System("system", "Mayday")

        /** The actor of a [kind] with its [ref], as adapters store and send it. */
        fun of(
            kind: ActorKind,
            ref: String,
            name: String,
            onBehalfOf: UUID? = null,
        ): Actor =
            when (kind) {
                ActorKind.USER -> User(Ids.of(ref, "user id"), name)
                ActorKind.AGENT -> Agent(Ids.of(ref, "agent id"), name, onBehalfOf)
                ActorKind.SYSTEM -> System(ref, name)
                ActorKind.INTEGRATION -> Integration(ref, name)
            }
    }
}
