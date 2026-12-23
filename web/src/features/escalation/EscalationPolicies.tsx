import { useState } from "react";
import { BellRing, Pencil, Plus, Trash2 } from "lucide-react";
import type { Team, TeamMember } from "@/gen/mayday/v1/directory_pb";
import type { EscalationPolicy } from "@/gen/mayday/v1/escalation_pb";
import type { Schedule } from "@/gen/mayday/v1/oncall_pb";
import { items, rpc } from "@/lib/api";
import { useLiveQuery } from "@/lib/hooks";
import { useToast } from "@/lib/toast";
import { Badge, Button, Card, CardHeader, Dialog, Empty, Spinner } from "@/components/ui";
import { useTargetName } from "@/features/escalation/useTargetName";
import { PolicyForm } from "@/features/escalation/PolicyForm";

export function EscalationPolicies({ team, members, schedules }: { team: Team; members: TeamMember[]; schedules?: Schedule[] }) {
  const isOwner = team.canManageOnCall;
  const toast = useToast();
  const list = useLiveQuery(() => items(rpc.escalation.listPolicies({ teamId: team.id })), [team.id], ["escalation.changed"]);
  const targetName = useTargetName((list.data ?? []).flatMap((p) => p.levels.flatMap((l) => l.targets)), schedules);
  const [editing, setEditing] = useState<EscalationPolicy | "new" | null>(null);
  return (
    <Card>
      <CardHeader title="Escalation policies" action={isOwner && <Button size="sm" variant="outline" onClick={() => setEditing("new")}><Plus /> New policy</Button>} />
      {!list.data ? <div className="flex justify-center p-6"><Spinner /></div> : list.data.length === 0 ? (
        <Empty icon={<BellRing />} title="No escalation policies">
          {isOwner ? "Tell Mayday who to page when an alert fires, and who is next when nobody acknowledges." : "A team owner can create an escalation policy."}
        </Empty>
      ) : (
        <div className="divide-y">
          {list.data.map((p) => (
            <div key={p.id} className="space-y-2 px-4 py-3">
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-medium">{p.name}</span>
                {p.teamDefault && <Badge tone="solid">Default</Badge>}
                {p.repeat > 0 && <Badge tone="outline">Repeats {p.repeat}×</Badge>}
                <span className="flex-1" />
                {isOwner && <Button size="sm" variant="ghost" onClick={() => setEditing(p)}><Pencil /> Edit</Button>}
                {isOwner && <Button size="icon" variant="ghost" aria-label={`Delete ${p.name}`}
                  onClick={() => toast.undoable(`Policy ${p.name} will be deleted. Its active escalations stop.`, () => rpc.escalation.deletePolicy({ id: p.id }))}><Trash2 /></Button>}
              </div>
              {p.description && <p className="text-[12px] text-muted-foreground">{p.description}</p>}
              <ol className="space-y-1">
                {p.levels.map((l, i) => (
                  <li key={i} className="flex flex-wrap items-center gap-2 text-[12.5px]">
                    <span className="w-5 text-[11px] text-muted-foreground">{i + 1}</span>
                    <span className="flex-1">{l.targets.map(targetName).join(", ")}</span>
                    <span className="text-[11.5px] text-muted-foreground">{i < p.levels.length - 1 || p.repeat > 0 ? `next after ${l.delayMinutes} min` : `ack within ${l.delayMinutes} min`}</span>
                  </li>
                ))}
              </ol>
            </div>
          ))}
        </div>
      )}
      <Dialog open={!!editing} onOpenChange={(o) => !o && setEditing(null)}>
        {editing && <PolicyForm team={team} members={members} schedules={schedules ?? []} policy={editing === "new" ? undefined : editing}
          first={!list.data?.length} onDone={() => { setEditing(null); list.reload(); }} />}
      </Dialog>
    </Card>
  );
}
