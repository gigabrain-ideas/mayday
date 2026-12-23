import { useState } from "react";
import { Plus } from "lucide-react";
import { rpc } from "@/lib/api";
import { useToast } from "@/lib/toast";
import { Button, Field, Input, Switch } from "@/components/ui";

const blankMcp = { name: "", url: "", headerName: "Authorization", credential: "", toolAllowlist: "", useAgentIdentity: false };

export function McpServerForm({ onSaved }: { onSaved: () => void }) {
  const toast = useToast();
  const [form, setForm] = useState(blankMcp);
  return (
    <form className="space-y-3 border-t p-4" onSubmit={async (e) => {
      e.preventDefault();
      try {
        await rpc.agents.saveMcpServer({
          name: form.name, url: form.url, useAgentIdentity: form.useAgentIdentity, enabled: true,
          headerName: form.useAgentIdentity ? "" : form.headerName, credential: !form.useAgentIdentity && form.credential ? form.credential : undefined,
          toolAllowlist: form.toolAllowlist.split(",").map((x) => x.trim()).filter(Boolean),
        });
        setForm(blankMcp);
        onSaved();
      } catch (err) { toast.error(err); }
    }}>
      <div className="grid gap-3 sm:grid-cols-2">
        <Field label="Name"><Input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} required placeholder="Grafana" /></Field>
        <Field label="URL"><Input type="url" value={form.url} onChange={(e) => setForm({ ...form, url: e.target.value })} required placeholder="https://mcp.internal/grafana" /></Field>
      </div>
      <label className="flex items-start gap-2">
        <Switch checked={form.useAgentIdentity} onCheckedChange={(c) => setForm({ ...form, useAgentIdentity: c })} />
        <span>
          Use agent identity
          <span className="block text-[11px] text-muted-foreground">Sends the token and custom headers of the LLM provider settings, for example to the tools gateway of your cloud.</span>
        </span>
      </label>
      {!form.useAgentIdentity && (
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="Auth header"><Input value={form.headerName} onChange={(e) => setForm({ ...form, headerName: e.target.value })} /></Field>
          <Field label="Credential"><Input type="password" value={form.credential} onChange={(e) => setForm({ ...form, credential: e.target.value })} placeholder="Bearer ..." autoComplete="off" /></Field>
        </div>
      )}
      <Field label="Allowed tools (optional)" hint="Comma separated. Empty allows all tools."><Input value={form.toolAllowlist} onChange={(e) => setForm({ ...form, toolAllowlist: e.target.value })} /></Field>
      <Button type="submit" variant="outline"><Plus /> Add MCP server</Button>
    </form>
  );
}
