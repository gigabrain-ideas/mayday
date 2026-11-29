package mayday

import java.util.concurrent.CopyOnWriteArrayList
import mayday.agents.ToolCatalog

/** Tools that a test adds to the agent catalog, as the remote MCP servers would. */
class ExtraTools : CopyOnWriteArrayList<ToolCatalog>()
