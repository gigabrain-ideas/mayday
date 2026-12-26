package mayday.agents.domain.model

enum class ToolAccess {
    /** It reads Mayday data. */
    READ,

    /** It changes Mayday data. */
    WRITE,

    /** A tool of a remote MCP server. Mayday does not know what it changes, so it never counts as a read. The remote server decides on the rights. */
    REMOTE,
    ;

    /** Only the built-in agent ([internal]) gets remote tools. */
    fun offeredTo(internal: Boolean) = internal || this != REMOTE
}
