import { useState } from "react";
import { CalendarClock, Plus } from "lucide-react";
import type { Team, TeamMember } from "@/gen/mayday/v1/directory_pb";
import type { Schedule } from "@/gen/mayday/v1/oncall_pb";
import { cn } from "@/lib/utils";
import { Button, Card, CardHeader, Dialog, Empty, Spinner } from "@/components/ui";
import { ScheduleView } from "@/features/oncall/ScheduleView";
import { ScheduleForm } from "@/features/oncall/ScheduleForm";

export function Schedules({ team, members, schedules, shown, onPick, onSaved }: {
  team: Team; members: TeamMember[]; schedules?: Schedule[]; shown?: Schedule; onPick: (id: string) => void; onSaved: () => void;
}) {
  const isOwner = team.canManageOnCall;
  const [editing, setEditing] = useState<Schedule | "new" | null>(null);
  return (
    <>
      <Card>
        <CardHeader title="Schedules" action={isOwner && <Button size="sm" variant="outline" onClick={() => setEditing("new")}><Plus /> New schedule</Button>} />
        {!schedules ? <div className="flex justify-center p-8"><Spinner /></div> : schedules.length === 0 ? (
          <Empty icon={<CalendarClock />} title="No schedules">{isOwner ? "Create a rotation of team members." : "A team owner can create a rotation."}</Empty>
        ) : (
          <>
            <div className="flex flex-wrap gap-1 border-b px-4 py-2">
              {schedules.map((s) => (
                <button key={s.id} onClick={() => onPick(s.id)}
                  className={cn("rounded-full px-3 py-1 text-[11.5px] font-medium uppercase tracking-wider", s.id === shown?.id ? "bg-primary text-primary-foreground" : "text-muted-foreground hover:bg-accent")}>
                  {s.name}
                </button>
              ))}
            </div>
            {shown && <ScheduleView key={shown.id} schedule={shown} onEdit={() => setEditing(shown)} />}
          </>
        )}
      </Card>
      <Dialog open={!!editing} onOpenChange={(o) => !o && setEditing(null)}>
        {editing && <ScheduleForm team={team} members={members} schedule={editing === "new" ? undefined : editing}
          onDone={(s) => { setEditing(null); onSaved(); if (s) onPick(s.id); }} />}
      </Dialog>
    </>
  );
}
