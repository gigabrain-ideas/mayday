import { SEVERITIES } from "@/lib/enums";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { SettingType, type SettingDef } from "@/gen/mayday/v1/policy_pb";
import { Input, NativeSelect, Switch } from "@/components/ui";

export function ValueInput({ def, value, onChange, disabled }: { def: SettingDef; value: string; onChange: (v: string) => void; disabled?: boolean }) {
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
