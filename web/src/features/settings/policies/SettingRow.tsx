import { useState } from "react";
import { Lock, LockOpen, MessageSquarePlus, ShieldCheck } from "lucide-react";
import { Enforcement, Scope, Strictness, type EffectiveSetting, type SettingDef } from "@/gen/mayday/v1/policy_pb";
import { Badge, Button, EnumSelect, Tip } from "@/components/ui";
import { ValueInput } from "@/features/settings/policies/ValueInput";

const ENFORCEMENTS: [Enforcement, string][] = [[Enforcement.NONE, "No enforcement"], [Enforcement.MINIMUM, "Minimum"], [Enforcement.LOCKED, "Locked"]];

export function SettingRow(props: {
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
        {!eff.editable && eff.requestable && !isAdmin && <Button size="sm" variant="outline" onClick={() => props.onRequest(value)}><MessageSquarePlus /> Request change</Button>}
      </div>
    </div>
  );
}
