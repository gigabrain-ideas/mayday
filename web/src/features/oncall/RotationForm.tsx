import { ArrowDown, ArrowUp, Clock, Trash2 } from "lucide-react";
import { create } from "@bufbuild/protobuf";
import { timestampNow } from "@bufbuild/protobuf/wkt";
import type { TeamMember } from "@/gen/mayday/v1/directory_pb";
import { DailyWindowSchema, PeriodUnit, type DailyWindow, type ScheduleRotation } from "@/gen/mayday/v1/oncall_pb";
import { useUserName } from "@/lib/people";
import { toLocalInput } from "@/lib/utils";
import { Button, Field, Input, EnumSelect, NativeSelect } from "@/components/ui";
import { UNITS, unitName, canCover } from "@/features/oncall/schedule";

const MAX_WINDOWS = 12;
export type RotationDraft = { name: string; startsAt: string; periodLength: string; periodUnit: PeriodUnit; participants: string[]; windows: DailyWindow[] };

export const draft = (r?: ScheduleRotation): RotationDraft => ({
  name: r?.name ?? "",
  startsAt: toLocalInput(r?.startsAt ?? timestampNow()),
  periodLength: String(r?.periodLength ?? 1),
  periodUnit: r?.periodUnit ?? PeriodUnit.WEEKS,
  participants: r?.participants ?? [],
  windows: r?.windows ?? [],
});

export function RotationForm({ index, rotation: r, members, onChange, onRemove }: {
  index: number; rotation: RotationDraft; members: TeamMember[]; onChange: (r: RotationDraft) => void; onRemove?: () => void;
}) {
  const userName = useUserName(r.participants);
  // A schedule of more teams also has participants of the other teams.
  const name = (id: string) => members.find((m) => m.userId === id)?.name ?? userName(id);
  const move = (i: number, d: number) => {
    const p = [...r.participants];
    [p[i], p[i + d]] = [p[i + d], p[i]];
    onChange({ ...r, participants: p });
  };
  const setWindow = (i: number, w: DailyWindow) => onChange({ ...r, windows: r.windows.map((x, j) => (j === i ? w : x)) });
  return (
    <fieldset className="space-y-3 rounded-xl border p-3">
      <div className="flex items-center gap-2">
        <span className="eyebrow">Rotation {index + 1}</span>
        <span className="flex-1" />
        {onRemove && <Button type="button" size="icon" variant="ghost" aria-label={`Remove rotation ${index + 1}`} onClick={onRemove}><Trash2 /></Button>}
      </div>
      <div className="grid grid-cols-2 gap-3">
        <Field label="Rotation name"><Input value={r.name} placeholder="Business hours" onChange={(e) => onChange({ ...r, name: e.target.value })} /></Field>
        <Field label="First handoff"><Input type="datetime-local" value={r.startsAt} onChange={(e) => onChange({ ...r, startsAt: e.target.value })} required /></Field>
        <Field label="Period length"><Input type="number" min={1} value={r.periodLength} onChange={(e) => onChange({ ...r, periodLength: e.target.value })} required /></Field>
        <Field label="Unit">
          <EnumSelect type={PeriodUnit} options={UNITS.map((u) => [u, unitName(u)])} value={r.periodUnit} onChange={(periodUnit) => onChange({ ...r, periodUnit })} />
        </Field>
      </div>
      <Field group label="Daily hours" hint="Add hours to put the rotation on call only then. An end at or before the start ends on the next day.">
        <div className="space-y-1">
          {r.windows.length === 0 && <p className="text-[12px] text-muted-foreground">On call all day.</p>}
          {r.windows.map((w, i) => (
            <div key={i} className="flex items-center gap-2">
              <Input type="time" value={w.start} aria-label="From" onChange={(e) => setWindow(i, { ...w, start: e.target.value })} required />
              <span className="text-muted-foreground">–</span>
              <Input type="time" value={w.end} aria-label="Until" onChange={(e) => setWindow(i, { ...w, end: e.target.value })} required />
              <Button type="button" size="icon" variant="ghost" aria-label="Remove hours" onClick={() => onChange({ ...r, windows: r.windows.filter((_, j) => j !== i) })}><Trash2 /></Button>
            </div>
          ))}
          {r.windows.length < MAX_WINDOWS && (
            <Button type="button" size="sm" variant="ghost" onClick={() => onChange({ ...r, windows: [...r.windows, create(DailyWindowSchema, { start: "09:00", end: "17:00" })] })}><Clock /> Add hours</Button>
          )}
        </div>
      </Field>
      <Field group label="Rotation order" hint="Only team members can be in the rotation.">
        <div className="space-y-1">
          {r.participants.map((id, i) => (
            <div key={id} className="flex items-center gap-2 rounded-lg border px-2 py-1">
              <span className="w-5 text-[11px] text-muted-foreground">{i + 1}</span>
              <span className="flex-1">{name(id)}</span>
              <Button type="button" size="icon" variant="ghost" aria-label="Move up" disabled={i === 0} onClick={() => move(i, -1)}><ArrowUp /></Button>
              <Button type="button" size="icon" variant="ghost" aria-label="Move down" disabled={i === r.participants.length - 1} onClick={() => move(i, 1)}><ArrowDown /></Button>
              <Button type="button" size="icon" variant="ghost" aria-label="Remove" onClick={() => onChange({ ...r, participants: r.participants.filter((x) => x !== id) })}><Trash2 /></Button>
            </div>
          ))}
          <NativeSelect value="" aria-label="Add to rotation" onChange={(e) => e.target.value && onChange({ ...r, participants: [...r.participants, e.target.value] })}>
            <option value="">Add a team member…</option>
            {members.filter((m) => canCover(m) && !r.participants.includes(m.userId)).map((m) => <option key={m.userId} value={m.userId}>{m.name}</option>)}
          </NativeSelect>
        </div>
      </Field>
    </fieldset>
  );
}
