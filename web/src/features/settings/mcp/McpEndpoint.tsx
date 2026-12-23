import { Card, Field, Input } from "@/components/ui";

/** How an agent connects to the MCP server of Mayday. */
export function McpEndpoint() {
  const origin = window.location.origin;
  return (
    <Card className="p-5">
      <div className="eyebrow mb-3">Mayday MCP server</div>
      <p className="mb-3 text-muted-foreground">Agents connect to Mayday with the Streamable HTTP transport. Read tools are always on. Write tools follow the setting <code>mcp.write_enabled</code> and the RBAC of the token.</p>
      <Field label="Endpoint"><Input readOnly value={`${origin}/mcp`} onFocus={(e) => e.target.select()} /></Field>
      <pre className="mt-4 overflow-x-auto rounded-lg bg-muted p-3 text-[12px]">{`{
  "mcpServers": {
    "mayday": {
      "type": "http",
      "url": "${origin}/mcp",
      "headers": { "Authorization": "Bearer <token>" }
    }
  }
}`}</pre>
      <p className="mt-3 text-[12px] text-muted-foreground">
        Use a Keycloak access token. A service account token of the agent client acts as the agent. The delegated token of a run acts on behalf of the person who started it.
      </p>
    </Card>
  );
}
