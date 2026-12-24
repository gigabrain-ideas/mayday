import { useState } from "react";
import { Trash2, UserPlus } from "lucide-react";
import type { TeamMember } from "@/gen/mayday/v1/directory_pb";
import type { Schedule } from "@/gen/mayday/v1/oncall_pb";
import { items, rpc } from "@/lib/api";
import { useLiveQuery } from "@/lib/hooks";
import { useUserName } from "@/lib/people";
import { useToast } from "@/lib/toast";
import { dateTime } from "@/lib/utils";
import { Button, Card, CardHeader, Dialog, Empty, Spinner } from "@/components/ui";
import { inDays } from "@/features/oncall/schedule";
import { OverrideForm } from "@/features/oncall/OverrideForm";

export function Overrides({ schedule, members }: { schedule: Schedule; members: TeamMember[] }) {
  const toast = useToast();
  // One read of the clock: the server accepts at most 93 days.
  const [range] = useState(() => { const now = Date.now(); return { from: inDays(-1, now), to: inDays(92, now) }; });
  const list = useLiveQuery(() => items(rpc.oncall.listOverrides({ scheduleId: schedule.id, ...range })), [schedule.id], ["oncall.changed"]);
  const userName = useUserName((list.data ?? []).map((o) => o.userId));
  const [open, setOpen] = useState(false);
  return (
    <Card>
      <CardHeader title="Overrides" action={(schedule.canCoverSelf || schedule.canCoverOthers) && <Button size="sm" variant="outline" onClick={() => setOpen(true)}><UserPlus /> Add override</Button>} />
      {!list.data ? <div className="flex justify-center p-6"><Spinner /></div> : list.data.length === 0 ? (
        <Empty title="No overrides">When someone is sick or busy, a team member covers for a set period.</Empty>
      ) : (
        <div className="divide-y">
          {list.data.map((o) => (
            <div key={o.id} className="flex flex-wrap items-center gap-3 px-4 py-3">
              <div className="flex-1">
                <div>{userName(o.userId)}</div>
                <div className="text-[12px] text-muted-foreground">{dateTime(o.startsAt)} – {dateTime(o.endsAt)}{o.reason && ` · ${o.reason}`}</div>
              </div>
              {o.canRemove && (
                <Button variant="ghost" size="icon" aria-label="Remove override"
                  onClick={() => toast.undoable(`The override of ${userName(o.userId)} will be removed.`, () => rpc.oncall.deleteOverride({ id: o.id }))}><Trash2 /></Button>
              )}
            </div>
          ))}
        </div>
      )}
      <Dialog open={open} onOpenChange={setOpen}>
        {open && <OverrideForm schedule={schedule} members={members} onDone={() => { setOpen(false); list.reload(); }} />}
      </Dialog>
    </Card>
  );
}
