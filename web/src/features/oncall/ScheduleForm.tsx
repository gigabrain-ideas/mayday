import { useState } from "react";
import { Plus } from "lucide-react";
import type { Team, TeamMember } from "@/gen/mayday/v1/directory_pb";
import type { Schedule } from "@/gen/mayday/v1/oncall_pb";
import { rpc } from "@/lib/api";
import { useToast } from "@/lib/toast";
import { fromLocalInput } from "@/lib/utils";
import { Button, DialogContent, Field, Input } from "@/components/ui";
import { type RotationDraft, draft, RotationForm } from "@/features/oncall/RotationForm";

const MAX_ROTATIONS = 10;

const ZONES: string[] = (() => {
  try { return (Intl as unknown as { supportedValuesOf(k: string): string[] }).supportedValuesOf("timeZone"); } catch { return ["UTC"]; }
})();

export function ScheduleForm({ team, members, schedule, onDone }: { team: Team; members: TeamMember[]; schedule?: Schedule; onDone: (s?: Schedule) => void }) {
  const toast = useToast();
  const [f, setF] = useState(() => ({
    name: schedule?.name ?? "Primary",
    timeZone: schedule?.timeZone ?? Intl.DateTimeFormat().resolvedOptions().timeZone ?? "UTC",
    rotations: schedule?.rotations.length ? schedule.rotations.map(draft) : [draft()],
  }));
  const setRotation = (i: number, r: RotationDraft) => setF({ ...f, rotations: f.rotations.map((x, j) => (j === i ? r : x)) });
  const save = async () => {
    const rotations = f.rotations.map((r) => ({ ...r, startsAt: fromLocalInput(r.startsAt), periodLength: Number(r.periodLength) }));
    const body = { name: f.name, timeZone: f.timeZone, rotations };
    try {
      onDone(schedule
        ? await rpc.oncall.updateSchedule({ ...body, id: schedule.id, version: schedule.version })
        : await rpc.oncall.createSchedule({ ...body, teamIds: [team.id] }));
    } catch (e) { toast.error(e); }
  };
  return (
    <DialogContent title={schedule ? `Edit ${schedule.name}` : `New schedule for ${team.name}`}
      description="Each rotation hands off at its start time, counted in the time zone of the schedule. A later rotation takes over where its hours overlap an earlier one.">
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save(); }}>
        <div className="grid grid-cols-2 gap-3">
          <Field label="Name"><Input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} required /></Field>
          <Field label="Time zone">
            <Input list="mayday-zones" value={f.timeZone} onChange={(e) => setF({ ...f, timeZone: e.target.value })} required />
            <datalist id="mayday-zones">{ZONES.map((z) => <option key={z} value={z} />)}</datalist>
          </Field>
        </div>
        {f.rotations.map((r, i) => (
          <RotationForm key={i} index={i} rotation={r} members={members} onChange={(next) => setRotation(i, next)}
            onRemove={f.rotations.length > 1 ? () => setF({ ...f, rotations: f.rotations.filter((_, j) => j !== i) }) : undefined} />
        ))}
        {f.rotations.length < MAX_ROTATIONS && (
          <Button type="button" variant="outline" size="sm" onClick={() => setF({ ...f, rotations: [...f.rotations, draft()] })}><Plus /> Add rotation</Button>
        )}
        <Button type="submit" className="w-full">Save schedule</Button>
      </form>
    </DialogContent>
  );
}
