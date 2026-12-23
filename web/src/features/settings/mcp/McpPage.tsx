import { Plug, Trash2 } from "lucide-react";
import { items, rpc } from "@/lib/api";
import { useQuery } from "@/lib/hooks";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { Badge, Button, Card, CardHeader, Empty } from "@/components/ui";
import { McpEndpoint } from "@/features/settings/mcp/McpEndpoint";
import { McpServerForm } from "@/features/settings/mcp/McpServerForm";

export function McpPage() {
  const { isAdmin } = useSession();
  const toast = useToast();
  const { data, reload } = useQuery(() => items(rpc.agents.listMcpServers({})), []);
  return (
    <div className="grid gap-5 xl:grid-cols-2">
      <McpEndpoint />
      <Card>
        <CardHeader title="Tool gateway" />
        <p className="px-4 pt-3 text-muted-foreground">MCP servers that the built-in agent can use, for example your observability, Git or ticket systems.</p>
        <div className="divide-y">
          {data?.map((s) => (
            <div key={s.id} className="flex items-center gap-3 px-4 py-3">
              <Plug className="size-4" />
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2">
                  {s.name} {!s.enabled && <Badge tone="warning">Disabled</Badge>} {s.useAgentIdentity && <Badge tone="outline">Agent identity</Badge>}
                </div>
                <div className="truncate text-[12px] text-muted-foreground">
                  {s.url}{s.toolAllowlist.length ? ` · ${s.toolAllowlist.length} tools allowed` : " · all tools"}
                </div>
              </div>
              {isAdmin && <Button size="icon" variant="ghost" aria-label="Remove" onClick={() => toast.undoable(`${s.name} will be removed.`, () => rpc.agents.deleteMcpServer({ id: s.id }).then(reload))}><Trash2 /></Button>}
            </div>
          ))}
          {data?.length === 0 && <Empty title="No MCP servers" />}
        </div>
        {isAdmin && <McpServerForm onSaved={reload} />}
      </Card>
    </div>
  );
}
