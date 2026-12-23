import { useState } from "react";
import { Lock, LockOpen, MessageSquarePlus, ShieldCheck } from "lucide-react";
import { Code, ConnectError } from "@connectrpc/connect";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { ChangeRequestStatus, Enforcement, Scope, SettingType, Strictness, type ChangeRequest, type EffectiveSetting, type SettingDef } from "@/gen/mayday/v1/policy_pb";
import { items, rpc } from "@/lib/api";
import { enumLabel, SEVERITIES } from "@/lib/enums";
import { useLiveQuery } from "@/lib/hooks";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { ago } from "@/lib/utils";
import { LoadFailed } from "@/components/LoadFailed";
import { Badge, Button, Card, Dialog, DialogContent, Empty, Field, EnumSelect, Input, NativeSelect, Spinner, Switch, Textarea, Tip } from "@/components/ui";

function ValueInput({ def, value, onChange, disabled }: { def: SettingDef; value: string; onChange: (v: string) => void; disabled?: boolean }) {
  if (def.type === SettingType.BOOL) return <Switch checked={value === "true"} onCheckedChange={(c) => onChange(String(c))} disabled={disabled} aria-label={def.label} />;
  if (def.type === SettingType.SEVERITY) {
    return (
      <NativeSelect value={value} onChange={(e) => onChange(e.target.value)} disabled={disabled} className="w-32" aria-label={def.label}>
        {[...SEVERITIES.map((s) => Severity[s]), "NONE"].map((s) => <option key={s}>{s}</option>)}
      </NativeSelect>
    );
  }
  return <Input value={value} onChange={(e) => onChange(e.target.value)} disabled={disabled} className="w-32" type={def.type === SettingType.INT ? "number" : "text"} min={def.min} max={def.max} aria-label={def.label} />;
}

export function PoliciesPage() {
  const { teams, projects } = useSession();
  const [scope, setScope] = useState(Scope.ORG);
  const [scopeId, setScopeId] = useState("");
  const ready = scope === Scope.ORG || !!scopeId;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center gap-2">
        <div className="inline-flex rounded-full border bg-card p-0.5">
          {[Scope.ORG, Scope.PROJECT, Scope.TEAM].map((s) => (
            <button key={s} onClick={() => { setScope(s); setScopeId(""); }}
              className={`h-8 rounded-full px-4 text-[11.5px] font-medium uppercase tracking-wider ${scope === s ? "bg-primary text-primary-foreground" : "text-muted-foreground hover:text-foreground"}`}>
              {s === Scope.ORG ? "Organization" : enumLabel(Scope, s)}
            </button>
          ))}
        </div>
        {scope !== Scope.ORG && (
          <NativeSelect value={scopeId} onChange={(e) => setScopeId(e.target.value)} className="w-64" aria-label={enumLabel(Scope, scope)}>
            <option value="">Select a {Scope[scope].toLowerCase()}</option>
            {(scope === Scope.TEAM ? teams : projects).map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}
          </NativeSelect>
        )}
        <p className="w-full text-[12px] text-muted-foreground">
          Teams inherit from their project, and projects from the organization. Administrators can lock a setting or set a minimum that lower levels cannot weaken.
        </p>
      </div>
      {ready ? <Settings key={`${scope}:${scopeId}`} scope={scope} scopeId={scope === Scope.ORG ? "org" : scopeId} />
        : <Card><Empty title={`Select a ${Scope[scope].toLowerCase()}`} /></Card>}
    </div>
  );
}

/** The settings of one level. The caller gives each level its own key: no value of one level stays on the screen of the next. */
function Settings({ scope, scopeId }: { scope: Scope; scopeId: string }) {
  const { isAdmin } = useSession();
  const toast = useToast();
  const [request, setRequest] = useState<{ def: SettingDef; value: string } | null>(null);
  const { data, error, reload } = useLiveQuery(() => rpc.policy.getSettings({ scope, scopeId }), [scope, scopeId], ["setting.changed"]);

  const save = async (def: SettingDef, value: string, enforcement: Enforcement) => {
    try {
      await rpc.policy.setSetting({ scope, scopeId, key: def.key, value, enforcement });
      reload();
    } catch (e) {
      if (ConnectError.from(e).code === Code.FailedPrecondition) setRequest({ def, value });
      else toast.error(e);
    }
  };
  const clear = async (key: string) => {
    try { await rpc.policy.clearSetting({ scope, scopeId, key }); reload(); } catch (e) { toast.error(e); }
  };

  if (error && !data) return <Card><LoadFailed what="settings" error={error} onRetry={reload} /></Card>;
  if (!data) return <div className="flex justify-center p-10"><Spinner /></div>;
  return (
    <>
      <Card className="divide-y">
        {data.schema.filter((d) => d.scopes.includes(scope)).map((def) => {
          const eff = data.effective.find((e) => e.key === def.key)!;
          const own = data.raw.find((r) => r.key === def.key);
          // A saved, reset or remotely changed value gives the row new inputs.
          return (
            <SettingRow key={[def.key, own?.value, own?.enforcement, eff.value].join("|")} def={def} eff={eff} own={own?.value} ownEnforcement={own?.enforcement ?? Enforcement.NONE}
              exception={own?.exception} isAdmin={isAdmin} lockedHere={eff.enforcement !== Enforcement.NONE && eff.enforcedBy !== scope}
              onSave={(v, enf) => save(def, v, enf)} onClear={() => clear(def.key)} onRequest={(v) => setRequest({ def, value: v })} />
          );
        })}
      </Card>
      {request && <RequestChange def={request.def} proposed={request.value} scope={scope} scopeId={scopeId} onClose={() => setRequest(null)} />}
    </>
  );
}

const ENFORCEMENTS: [Enforcement, string][] = [[Enforcement.NONE, "No enforcement"], [Enforcement.MINIMUM, "Minimum"], [Enforcement.LOCKED, "Locked"]];

function SettingRow(props: {
  def: SettingDef; eff: EffectiveSetting; own?: string; ownEnforcement: Enforcement; exception?: boolean; isAdmin: boolean;
  lockedHere: boolean; onSave: (v: string, e: Enforcement) => void; onClear: () => void; onRequest: (v: string) => void;
}) {
  const { def, eff, own, ownEnforcement, isAdmin, lockedHere } = props;
  const [value, setValue] = useState(own ?? eff.value);
  const [enf, setEnf] = useState(ownEnforcement);
  const dirty = value !== (own ?? eff.value) || enf !== ownEnforcement;
  const inherited = own === undefined;
  return (
    <div className="grid gap-3 px-5 py-4 md:grid-cols-[minmax(0,1fr)_auto] md:items-center">
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-2">
          <span className="font-medium">{def.label}</span>
          {lockedHere && (
            <Tip content={`Enforced at ${Scope[eff.enforcedBy].toLowerCase()} level: ${eff.enforcement === Enforcement.LOCKED ? "locked" : `minimum ${eff.enforcedValue}`}`}>
              <Badge tone="warning"><Lock />{eff.enforcement === Enforcement.LOCKED ? "Locked" : `Min ${eff.enforcedValue}`}</Badge>
            </Tip>
          )}
          {ownEnforcement !== Enforcement.NONE && <Badge tone="solid"><ShieldCheck />{ownEnforcement === Enforcement.LOCKED ? "Locks lower levels" : "Minimum for lower levels"}</Badge>}
          {props.exception && <Badge tone="outline">Approved exception</Badge>}
          {inherited && <span className="eyebrow">inherited{eff.source ? ` from ${Scope[eff.source].toLowerCase()}` : " default"}</span>}
        </div>
        <p className="mt-1 text-[12px] text-muted-foreground">{def.description}</p>
        <code className="text-[11px] text-muted-foreground">{def.key}</code>
      </div>
      <div className="flex flex-wrap items-center gap-2 md:justify-end">
        <ValueInput def={def} value={value} onChange={setValue} disabled={!eff.editable && !lockedHere} />
        {isAdmin && (
          <EnumSelect type={Enforcement} value={enf} onChange={setEnf} className="w-36" aria-label="Enforcement"
            options={ENFORCEMENTS.filter(([e]) => e !== Enforcement.MINIMUM || def.strictness !== Strictness.NONE)} />
        )}
        {eff.editable && <Button size="sm" onClick={() => props.onSave(value, enf)} disabled={!dirty}>Save</Button>}
        {eff.resettable && <Tip content="Remove the value at this level and inherit again"><Button size="sm" variant="ghost" onClick={props.onClear}><LockOpen /> Reset</Button></Tip>}
        {!eff.editable && !isAdmin && <Button size="sm" variant="outline" onClick={() => props.onRequest(value)}><MessageSquarePlus /> Request change</Button>}
      </div>
    </div>
  );
}

function RequestChange({ def, proposed, scope, scopeId, onClose }: { def: SettingDef; proposed: string; scope: Scope; scopeId: string; onClose: () => void }) {
  const toast = useToast();
  const [value, setValue] = useState(proposed);
  const [reason, setReason] = useState("");
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent title="Request a change" description={`An administrator reviews requests for “${def.label}”. If approved, the value applies as an exception at this level.`}>
        <form className="space-y-4" onSubmit={async (e) => {
          e.preventDefault();
          try {
            await rpc.policy.requestChange({ scope, scopeId, key: def.key, value, reason });
            toast.show("Request sent to the administrators.", "success");
            onClose();
          } catch (err) { toast.error(err); }
        }}>
          <Field label="Proposed value"><ValueInput def={def} value={value} onChange={setValue} /></Field>
          <Field label="Reason"><Textarea value={reason} onChange={(e) => setReason(e.target.value)} placeholder="Why does this team need a different value?" required /></Field>
          <div className="flex justify-end gap-2"><Button type="button" variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit">Send request</Button></div>
        </form>
      </DialogContent>
    </Dialog>
  );
}

export function ChangeRequestsPage() {
  const { isAdmin, teamName, projects } = useSession();
  const toast = useToast();
  const { data, reload } = useLiveQuery(() => items(rpc.policy.listChangeRequests({})), [], ["change_request.*"]);
  const scopeName = (c: ChangeRequest) => c.scope === Scope.ORG ? "Organization" : c.scope === Scope.TEAM ? teamName(c.scopeId) : projects.find((p) => p.id === c.scopeId)?.name ?? c.scopeId;
  const decide = async (id: string, approve: boolean) => {
    try { await rpc.policy.decideChange({ id, approve, note: "" }); reload(); } catch (e) { toast.error(e); }
  };
  if (!data) return <div className="flex justify-center p-10"><Spinner /></div>;
  if (data.length === 0) return <Card><Empty icon={<MessageSquarePlus />} title="No change requests">When a setting is locked, people can request a change. Requests appear here.</Empty></Card>;
  return (
    <Card className="divide-y">
      {data.map((c) => (
        <div key={c.id} className="flex flex-wrap items-center gap-3 px-5 py-4">
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-2">
              <code>{c.key}</code> → <strong>{c.proposedValue}</strong>
              <span className="text-muted-foreground">for {scopeName(c)}</span>
              <Badge tone={c.status === ChangeRequestStatus.APPROVED ? "success" : c.status === ChangeRequestStatus.REJECTED ? "critical" : "warning"}>{enumLabel(ChangeRequestStatus, c.status)}</Badge>
            </div>
            <p className="mt-1 text-muted-foreground">“{c.reason}” — {c.requestedBy?.name}, {ago(c.createdAt)}{c.decidedBy ? ` · decided by ${c.decidedBy.name}` : ""}</p>
          </div>
          {isAdmin && c.status === ChangeRequestStatus.PENDING && (
            <div className="flex gap-2"><Button size="sm" variant="ghost" onClick={() => decide(c.id, false)}>Reject</Button><Button size="sm" onClick={() => decide(c.id, true)}>Approve</Button></div>
          )}
        </div>
      ))}
    </Card>
  );
}
