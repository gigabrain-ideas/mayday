import { useState } from "react";
import { ArrowDown, ArrowUp, Plus, Trash2 } from "lucide-react";
import { create } from "@bufbuild/protobuf";
import type { Team, TeamMember } from "@/gen/mayday/v1/directory_pb";
import { EscalationLevelSchema, EscalationTargetSchema, TargetKind, type EscalationLevel, type EscalationPolicy, type EscalationTarget } from "@/gen/mayday/v1/escalation_pb";
import type { Schedule } from "@/gen/mayday/v1/oncall_pb";
import { rpc } from "@/lib/api";
import { usePeopleSearch } from "@/lib/people";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { Button, DialogContent, Field, Input, NativeSelect, Switch } from "@/components/ui";
import { useTargetName } from "@/features/escalation/useTargetName";

/** A level in the form: the minutes are the text of the input. */
interface LevelDraft { delayMinutes: string; targets: EscalationTarget[] }

const draftLevel = (l: EscalationLevel): LevelDraft => ({ delayMinutes: String(l.delayMinutes), targets: l.targets });

export function PolicyForm({ team, members, schedules, policy, first, onDone }: {
  team: Team; members: TeamMember[]; schedules?: Schedule[]; policy?: EscalationPolicy; first: boolean; onDone: () => void;
}) {
  const toast = useToast();
  const { teamName } = useSession();
  const [q, setQ] = useState("");
  const found = usePeopleSearch(q);
  const [f, setF] = useState(() => ({
    name: policy?.name ?? "Default",
    description: policy?.description ?? "",
    repeat: String(policy?.repeat ?? 0),
    teamDefault: policy?.teamDefault ?? first,
    levels: (policy?.levels ?? [create(EscalationLevelSchema, { delayMinutes: 5 })]).map(draftLevel),
  }));
  const targetName = useTargetName(f.levels.flatMap((l) => l.targets), schedules);
  const setLevel = (i: number, l: LevelDraft) => setF({ ...f, levels: f.levels.map((x, j) => (j === i ? l : x)) });
  const move = (i: number, d: number) => {
    const l = [...f.levels];
    [l[i], l[i + d]] = [l[i + d], l[i]];
    setF({ ...f, levels: l });
  };
  const own = (schedules ?? []).filter((s) => s.teamIds.includes(team.id));
  const others = (schedules ?? []).filter((s) => !s.teamIds.includes(team.id));
  const memberIds = new Set(members.map((m) => m.userId));
  const people = [...found].sort((a, b) => Number(memberIds.has(b.id)) - Number(memberIds.has(a.id)) || a.name.localeCompare(b.name));
  const label = (t: EscalationTarget) => (t.kind === TargetKind.SCHEDULE && schedules?.some((s) => s.id === t.id) ? `${targetName(t)} (on call)` : targetName(t));
  const save = async () => {
    const body = { teamId: team.id, name: f.name, description: f.description, repeat: Number(f.repeat), teamDefault: f.teamDefault,
      levels: f.levels.map((l) => ({ delayMinutes: Number(l.delayMinutes), targets: l.targets })) };
    try {
      if (policy) await rpc.escalation.updatePolicy({ ...body, id: policy.id, version: policy.version });
      else await rpc.escalation.createPolicy(body);
      onDone();
    } catch (e) { toast.error(e); }
  };
  return (
    <DialogContent title={policy ? `Edit ${policy.name}` : `New escalation policy for ${team.name}`}
      description="Mayday pages level 1 when an alert fires. When nobody acknowledges in time, it pages the next level.">
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save(); }}>
        <Field label="Name"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} required /></Field>
        <Field label="Description"><Input value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} placeholder="Business hours and nights" /></Field>
        <Field label="People to page" hint="Search by name or email. The results show in the list of each level.">
          <Input type="search" value={q} onChange={(e) => setQ(e.target.value)} placeholder="Find a person" aria-label="Find a person" />
        </Field>
        <div className="space-y-3">
          {f.levels.map((l, i) => (
            <div key={i} className="space-y-2 rounded-xl border p-3">
              <div className="flex items-center gap-2">
                <span className="eyebrow flex-1">Level {i + 1}</span>
                <Button type="button" size="icon" variant="ghost" aria-label="Move level up" disabled={i === 0} onClick={() => move(i, -1)}><ArrowUp /></Button>
                <Button type="button" size="icon" variant="ghost" aria-label="Move level down" disabled={i === f.levels.length - 1} onClick={() => move(i, 1)}><ArrowDown /></Button>
                <Button type="button" size="icon" variant="ghost" aria-label="Remove level" disabled={f.levels.length === 1}
                  onClick={() => setF({ ...f, levels: f.levels.filter((_, j) => j !== i) })}><Trash2 /></Button>
              </div>
              {l.targets.map((t) => (
                <div key={`${t.kind}:${t.id}`} className="flex items-center gap-2 rounded-lg border px-2 py-1">
                  <span className="flex-1">{label(t)}</span>
                  <Button type="button" size="icon" variant="ghost" aria-label="Remove target"
                    onClick={() => setLevel(i, { ...l, targets: l.targets.filter((x) => x !== t) })}><Trash2 /></Button>
                </div>
              ))}
              <NativeSelect value="" aria-label={`Add to level ${i + 1}`} onChange={(e) => {
                const [name, id] = e.target.value.split(":");
                const kind = TargetKind[name as keyof typeof TargetKind];
                if (id && !l.targets.some((t) => t.kind === kind && t.id === id)) setLevel(i, { ...l, targets: [...l.targets, create(EscalationTargetSchema, { kind, id })] });
              }}>
                <option value="">Add who to page…</option>
                {own.length > 0 && <optgroup label="On call for a schedule of this team">{own.map((s) => <option key={s.id} value={`SCHEDULE:${s.id}`}>{s.name}</option>)}</optgroup>}
                {others.length > 0 && <optgroup label="On call for a schedule of another team">{others.map((s) => <option key={s.id} value={`SCHEDULE:${s.id}`}>{s.teamIds.map(teamName).join(", ")} · {s.name}</option>)}</optgroup>}
                <optgroup label="A person">{people.map((u) => <option key={u.id} value={`USER:${u.id}`}>{u.name}{memberIds.has(u.id) ? "" : ` · ${u.email}`}</option>)}</optgroup>
              </NativeSelect>
              <Field label="Minutes to acknowledge before the next level">
                <Input type="number" min={1} value={l.delayMinutes} onChange={(e) => setLevel(i, { ...l, delayMinutes: e.target.value })} required />
              </Field>
            </div>
          ))}
          {f.levels.length < 10 && (
            <Button type="button" size="sm" variant="outline" onClick={() => setF({ ...f, levels: [...f.levels, { delayMinutes: "10", targets: [] }] })}><Plus /> Add level</Button>
          )}
        </div>
        <div className="grid grid-cols-2 items-end gap-3">
          <Field label="Repeat all levels" hint="Extra cycles after the last level (0–9).">
            <Input type="number" min={0} max={9} value={f.repeat} onChange={(e) => setF({ ...f, repeat: e.target.value })} required />
          </Field>
          <label className="flex items-center gap-2 pb-2 text-[12.5px]">
            <Switch checked={f.teamDefault} onCheckedChange={(v) => setF({ ...f, teamDefault: v })} />
            Default for new alerts of {team.name}
          </label>
        </div>
        <p className="text-[11.5px] text-muted-foreground">Administrators can limit the minutes to acknowledge and the alert severities that page (settings “Longest escalation delay” and “Page from alert severity”).</p>
        <Button type="submit" className="w-full">Save policy</Button>
      </form>
    </DialogContent>
  );
}
