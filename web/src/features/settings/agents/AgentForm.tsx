import { Plus, Trash2 } from "lucide-react";
import { create } from "@bufbuild/protobuf";
import { AgentAction, AgentKind, AgentTriggerSchema, Delivery, TriggerEvent, type AgentInput, type AgentTrigger } from "@/gen/mayday/v1/agents_pb";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { OrgRole } from "@/gen/mayday/v1/identity_pb";
import { actionLabel, AGENT_ACTIONS, SEVERITIES } from "@/lib/enums";
import { useSession } from "@/lib/session";
import { Button, DialogContent, EnumSelect, Field, Input, MultiSelect, Switch, Textarea } from "@/components/ui";

const ROLES: [OrgRole, string][] = [[OrgRole.VIEWER, "Viewer (read)"], [OrgRole.MEMBER, "Member (read and write)"], [OrgRole.ADMIN, "Admin"]];
const DELIVERIES: [Delivery, string][] = [[Delivery.PUSH, "Push (webhook)"], [Delivery.PULL, "Pull (agent polls)"]];

export function AgentForm({ draft, isNew, onChange, onSave }: { draft: AgentInput; isNew: boolean; onChange: (d: AgentInput) => void; onSave: () => void }) {
  const { teams } = useSession();
  const internal = draft.kind === AgentKind.INTERNAL;
  const setTrigger = (i: number, t: Partial<AgentTrigger>) => onChange({ ...draft, triggers: draft.triggers.map((x, j) => (j === i ? { ...x, ...t } : x)) });
  return (
    <DialogContent title={isNew ? "Add external agent" : `Edit ${draft.name}`} className="max-w-2xl"
      description={internal ? "The built-in agent uses the LLM provider and the MCP tool gateway." : "An external agent receives work by webhook (push) or asks for it (pull), and reports back through MCP or the API."}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); onSave(); }}>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="Name"><Input value={draft.name} onChange={(e) => onChange({ ...draft, name: e.target.value })} required /></Field>
          <Field label="Own identity role" hint="Used for automatic runs. Manual runs use the role of the person.">
            <EnumSelect type={OrgRole} options={ROLES} value={draft.role} onChange={(role) => onChange({ ...draft, role })} />
          </Field>
        </div>
        <Field label="Description"><Input value={draft.description} onChange={(e) => onChange({ ...draft, description: e.target.value })} /></Field>
        {!internal && (<>
          <div className="grid gap-3 sm:grid-cols-[160px_1fr]">
            <Field label="Delivery">
              <EnumSelect type={Delivery} options={DELIVERIES} value={draft.delivery} onChange={(delivery) => onChange({ ...draft, delivery })} />
            </Field>
            {draft.delivery === Delivery.PUSH && <Field label="Endpoint URL"><Input type="url" value={draft.endpointUrl ?? ""} onChange={(e) => onChange({ ...draft, endpointUrl: e.target.value })} placeholder="https://agent.internal/mayday" required /></Field>}
          </div>
          <Field label="Keycloak client ID" hint="The service account of this client acts as the agent. Tokens it exchanges act for a person.">
            <Input value={draft.clientId ?? ""} onChange={(e) => onChange({ ...draft, clientId: e.target.value })} placeholder="acme-agent" required />
          </Field>
        </>)}
        <Field group label="Actions">
          <div className="flex flex-wrap gap-3">
            {AGENT_ACTIONS.map((a) => (
              <label key={a} className="flex items-center gap-1.5">
                <input type="checkbox" className="accent-current" checked={draft.actions.includes(a)}
                  onChange={(e) => onChange({ ...draft, actions: e.target.checked ? [...draft.actions, a] : draft.actions.filter((x) => x !== a) })} />
                {actionLabel(a)}
              </label>
            ))}
          </div>
        </Field>
        <Field group label="Automatic triggers" hint="When a matching alert fires, the agent starts by itself. Team policy can turn this off.">
          <div className="space-y-2">
            {draft.triggers.map((t, i) => (
              <div key={i} className="flex flex-wrap items-center gap-2">
                <EnumSelect type={AgentAction} options={draft.actions.map((a) => [a, actionLabel(a)])} value={t.action} onChange={(action) => setTrigger(i, { action })} className="w-44" />
                <span className="text-muted-foreground">for alerts from</span>
                <EnumSelect type={Severity} options={SEVERITIES.map((s) => [s, Severity[s]])} value={t.minSeverity} onChange={(minSeverity) => setTrigger(i, { minSeverity })} className="w-24" />
                <MultiSelect label="Teams" allLabel="All" value={t.teamIds} onChange={(v) => setTrigger(i, { teamIds: v })} options={teams.map((x) => ({ value: x.id, label: x.name }))} />
                <Button type="button" variant="ghost" size="icon" aria-label="Remove trigger" onClick={() => onChange({ ...draft, triggers: draft.triggers.filter((_, j) => j !== i) })}><Trash2 /></Button>
              </div>
            ))}
            <Button type="button" variant="ghost" size="sm" disabled={!draft.actions.length}
              onClick={() => onChange({ ...draft, triggers: [...draft.triggers, create(AgentTriggerSchema, { event: TriggerEvent.ALERT_CREATED, minSeverity: Severity.SEV2, action: draft.actions[0] })] })}><Plus /> Add trigger</Button>
          </div>
        </Field>
        {internal && (
          <Field label="Organization instructions" hint="Added to the system prompt. For example: our services run on Kubernetes in eu-west-1.">
            <Textarea value={draft.instructions} onChange={(e) => onChange({ ...draft, instructions: e.target.value })} />
          </Field>
        )}
        <div className="flex items-center justify-between border-t pt-4">
          <label className="flex items-center gap-2"><Switch checked={draft.enabled} onCheckedChange={(c) => onChange({ ...draft, enabled: c })} /> Enabled</label>
          <Button type="submit">Save</Button>
        </div>
      </form>
    </DialogContent>
  );
}
