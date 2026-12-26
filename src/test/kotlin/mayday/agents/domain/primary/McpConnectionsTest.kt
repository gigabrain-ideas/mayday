package mayday.agents.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.McpServerInput
import mayday.organization.domain.services.asCaller
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.Test
import kotlin.test.assertEquals

/** An administrator adds MCP servers and grants their tools to the built-in agent. */
@ComponentTest
class McpConnectionsTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val servers: McpServers,
        private val connections: McpConnections,
    ) {
        private suspend fun add(
            name: String,
            enabled: Boolean = true,
            allowlist: List<String> = emptyList(),
        ) = asCaller(f.admin) {
            servers.saveMcpServer(null, McpServerInput(name, "https://$name.example/mcp", "X-Key", "key-$name", allowlist, enabled))
        }

        @Test
        fun `the built-in agent gets the servers that are turned on, with their credential, and an external agent gets none`() =
            suspendTest {
                add("grafana")
                add("github", enabled = false)

                val granted = connections.connections(internal = true).single()

                assertEquals("grafana", granted.name)
                assertEquals("key-grafana", connections.credential(granted))
                assertEquals(emptyList(), connections.connections(internal = false))
            }

        @Test
        fun `an allowlist grants only its tools and an empty allowlist grants every tool`() =
            suspendTest {
                add("grafana", allowlist = listOf("query"))
                add("github")
                val byName = connections.connections(internal = true).associateBy { it.name }

                assertEquals(listOf(true, false), listOf("query", "delete").map(byName.getValue("grafana")::grants))
                assertEquals(true, byName.getValue("github").grants("delete"))
            }
    }
