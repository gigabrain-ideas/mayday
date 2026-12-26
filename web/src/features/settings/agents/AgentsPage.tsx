import { useState } from "react";
import { Bot, Plus, RotateCw, Trash2 } from "lucide-react";
import { create } from "@bufbuild/protobuf";
import { AgentAction, AgentInputSchema, AgentKind, Delivery, type AgentConfig, type AgentCredentials, type AgentInput } from "@/gen/mayday/v1/agents_pb";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { OrgRole } from "@/gen/mayday/v1/identity_pb";
import { items, rpc } from "@/lib/api";
import { actionLabel, enumLabel } from "@/lib/enums";
import { useLiveQuery } from "@/lib/hooks";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { Badge, Button, Card, CardHeader, Dialog, DialogContent, Spinner } from "@/components/ui";
import { SecretOnce } from "@/features/settings/agents/SecretOnce";
import { AgentForm } from "@/features/settings/agents/AgentForm";
import { RecentRuns } from "@/features/settings/agents/RecentRuns";

const blank = () => create(AgentInputSchema, {
  kind: AgentKind.EXTERNAL, delivery: Delivery.PUSH, endpointUrl: "", actions: [AgentAction.ANALYZE], role: OrgRole.VIEWER, enabled: true,
});

const inputOf = ({ name, description, kind, delivery, endpointUrl, actions, triggers, role, enabled, instructions, clientId }: AgentConfig) =>
  create(AgentInputSchema, { name, description, kind, delivery, endpointUrl, actions, triggers, role, enabled, instructions, clientId });

export function AgentsPage() {
  const { isAdmin, me } = useSession();
  const toast = useToast();
  const { data, reload } = useLiveQuery(() => items(rpc.agents.listAgents({})), [], ["agent.changed"]);
  const [edit, setEdit] = useState<{ id?: string; draft: AgentInput } | null>(null);
  const [creds, setCreds] = useState<AgentCredentials | null>(null);

  const save = async () => {
    if (!edit) return;
    try {
      if (edit.id) await rpc.agents.updateAgent({ id: edit.id, agent: edit.draft });
      else setCreds(await rpc.agents.createAgent(edit.draft));
      setEdit(null);
      reload();
    } catch (e) { toast.error(e); }
  };

  return (
    <div className="space-y-5">
      {!me.agentReady && (
        <Card className="flex items-center gap-3 p-4">
          <Bot className="size-5" />
          <p className="flex-1 text-muted-foreground">The built-in agent needs an LLM provider. {isAdmin ? "Configure it under LLM provider." : "Ask an administrator to configure it."} External agents work without it.</p>
        </Card>
      )}
      <Card>
        <CardHeader title="Agents" action={isAdmin && <Button size="sm" onClick={() => setEdit({ draft: blank() })}><Plus /> Add external agent</Button>} />
        {!data ? <div className="flex justify-center p-10"><Spinner /></div> : (
          <div className="divide-y">
            {data.map((a) => (
              <div key={a.id} className="flex flex-wrap items-center gap-3 px-4 py-3">
                <Bot className="size-5" />
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-medium">{a.name}</span>
                    <Badge tone="outline">{a.kind === AgentKind.INTERNAL ? "Built-in" : a.delivery === Delivery.PUSH ? "Push" : "Pull"}</Badge>
                    {!a.enabled && <Badge tone="warning">Disabled</Badge>}
                    <Badge tone="outline">{enumLabel(OrgRole, a.role)} identity</Badge>
                  </div>
                  <div className="mt-1 text-[12px] text-muted-foreground">
                    {a.actions.map((x) => actionLabel(x)).join(" · ")}
                    {a.triggers.length > 0 && ` — automatic: ${a.triggers.map((t) => `${actionLabel(t.action)} from ${Severity[t.minSeverity]}`).join(", ")}`}
                  </div>
                </div>
                {isAdmin && (
                  <div className="flex gap-1">
                    <Button size="sm" variant="ghost" onClick={() => setEdit({ id: a.id, draft: inputOf(a) })}>Edit</Button>
                    {a.kind === AgentKind.EXTERNAL && <Button size="sm" variant="ghost" onClick={() => rpc.agents.rotateAgentCredentials({ id: a.id }).then(setCreds).catch(toast.error)}><RotateCw /> Credentials</Button>}
                    {a.kind === AgentKind.EXTERNAL && <Button size="icon" variant="ghost" aria-label="Delete" onClick={() => toast.undoable(`${a.name} will be deleted.`, () => rpc.agents.deleteAgent({ id: a.id }).then(reload))}><Trash2 /></Button>}
                  </div>
                )}
              </div>
            ))}
          </div>
        )}
      </Card>
      <RecentRuns />
      <Dialog open={!!edit} onOpenChange={(o) => !o && setEdit(null)}>
        {edit && <AgentForm draft={edit.draft} isNew={!edit.id} onChange={(d) => setEdit({ ...edit, draft: d })} onSave={save} />}
      </Dialog>
      <Dialog open={!!creds} onOpenChange={(o) => !o && setCreds(null)}>
        {creds && (
          <DialogContent title={`Credentials for ${creds.agent?.name}`} description="Give these to the agent. They are shown once.">
            <div className="space-y-4">
              {creds.signingSecret && creds.agent?.delivery === Delivery.PUSH && <SecretOnce label="Webhook signing secret" value={creds.signingSecret} />}
              <p className="text-[12px] text-muted-foreground">
                Push agents receive POST requests with the header X-Mayday-Signature: sha256=HMAC(secret, timestamp + "." + body). Pull agents call
                the gRPC method AgentRunService.ClaimRuns or the MCP tool claim_agent_runs. Each run carries a delegated token when a person started it.
              </p>
            </div>
          </DialogContent>
        )}
      </Dialog>
    </div>
  );
}
