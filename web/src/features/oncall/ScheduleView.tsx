import { useMemo, useState } from "react";
import { Pencil, Trash2 } from "lucide-react";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";
import type { Schedule } from "@/gen/mayday/v1/oncall_pb";
import { items, rpc } from "@/lib/api";
import { useLiveQuery } from "@/lib/hooks";
import { useUserName } from "@/lib/people";
import { useToast } from "@/lib/toast";
import { cn, dateTime, duration } from "@/lib/utils";
import { Badge, Button, Spinner } from "@/components/ui";
import { DAY, ms, describe } from "@/features/oncall/schedule";

export function ScheduleView({ schedule, onEdit }: { schedule: Schedule; onEdit: () => void }) {
  const toast = useToast();
  const [from] = useState(() => { const d = new Date(); d.setHours(0, 0, 0, 0); return d; });
  const to = useMemo(() => new Date(from.getTime() + 14 * DAY), [from]);
  const periods = useLiveQuery(() => items(rpc.oncall.listPeriods({ scheduleId: schedule.id, from: timestampFromDate(from), to: timestampFromDate(to) })), [schedule.id, String(schedule.version)], ["oncall.changed"]);
  const userName = useUserName((periods.data ?? []).map((p) => p.userId));
  const span = to.getTime() - from.getTime();
  const people = [...new Set((periods.data ?? []).map((s) => s.userId ?? ""))];
  return (
    <div className="space-y-4 p-4">
      <div className="flex flex-wrap items-center gap-2 text-[12px] text-muted-foreground">
        <span>{schedule.timeZone}</span>
        <span className="flex-1" />
        {schedule.canManage && <Button size="sm" variant="ghost" onClick={onEdit}><Pencil /> Edit</Button>}
        {schedule.canManage && <Button size="sm" variant="ghost" aria-label="Delete schedule"
          onClick={() => toast.undoable(`Schedule ${schedule.name} and its overrides will be deleted.`, () => rpc.oncall.deleteSchedule({ id: schedule.id }))}><Trash2 /></Button>}
      </div>
      <ul className="space-y-0.5 text-[12px] text-muted-foreground">{schedule.rotations.map((r, i) => <li key={i}>{describe(r, i)}</li>)}</ul>
      {!periods.data ? <div className="flex justify-center p-6"><Spinner /></div> : (
        <>
          <div className="relative h-10 overflow-hidden rounded-xl border" aria-label="Next 14 days">
            {periods.data.map((s) => {
              const left = ((ms(s.startsAt) - from.getTime()) / span) * 100;
              const width = ((ms(s.endsAt) - ms(s.startsAt)) / span) * 100;
              const shade = ["bg-foreground/80", "bg-foreground/55", "bg-foreground/35", "bg-foreground/20"][people.indexOf(s.userId ?? "") % 4];
              return (
                <div key={ms(s.startsAt)} title={`${s.userId ? userName(s.userId) : "Nobody"} · ${dateTime(s.startsAt)} – ${dateTime(s.endsAt)}`}
                  className={cn("absolute inset-y-0 border-r border-background", !s.userId ? "bg-destructive/70" : s.overrideId ? "bg-warning" : shade)}
                  style={{ left: `${left}%`, width: `${width}%` }} />
              );
            })}
            {Array.from({ length: 13 }, (_, i) => <div key={i} className="absolute inset-y-0 w-px bg-background/60" style={{ left: `${((i + 1) / 14) * 100}%` }} />)}
          </div>
          <div className="flex justify-between text-[11px] text-muted-foreground"><span>{from.toLocaleDateString()}</span><span>{new Date(to.getTime() - 1).toLocaleDateString()}</span></div>
          <div className="divide-y rounded-xl border">
            {periods.data.map((s) => (
              <div key={ms(s.startsAt)} className="flex flex-wrap items-center gap-3 px-3 py-2">
                <span className="w-40 truncate">{s.userId ? userName(s.userId) : <Badge tone="critical">Nobody</Badge>}</span>
                <span className="flex-1 text-[12px] text-muted-foreground">{dateTime(s.startsAt)} – {dateTime(s.endsAt)} · {duration((ms(s.endsAt) - ms(s.startsAt)) / 60000)}</span>
                {s.overrideId && <Badge tone="warning">Override</Badge>}
              </div>
            ))}
          </div>
        </>
      )}
    </div>
  );
}
