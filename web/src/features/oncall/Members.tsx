import { Lock, Trash2, Users } from "lucide-react";
import type { Team, TeamMember } from "@/gen/mayday/v1/directory_pb";
import { TeamRole } from "@/gen/mayday/v1/identity_pb";
import { rpc } from "@/lib/api";
import { useToast } from "@/lib/toast";
import { cn } from "@/lib/utils";
import { PersonSelect } from "@/components/PersonSelect";
import { Badge, Button, Card, CardHeader, Empty, EnumSelect, Spinner } from "@/components/ui";

export function Members({ team, members, onChange }: { team: Team; members?: TeamMember[]; onChange: () => void }) {
  const isOwner = team.canManageMembers;
  const toast = useToast();
  const set = (userId: string, role?: TeamRole) =>
    rpc.directory.setTeamMember({ teamId: team.id, userId, role }).then(onChange).catch(toast.error);
  const membersLocked = team.memberGroups.length > 0;
  const ownersLocked = team.ownerGroups.length > 0;
  return (
    <Card className="self-start">
      <CardHeader title={<span className="flex items-center gap-2"><Users className="size-4" /> Members</span>} />
      {(membersLocked || ownersLocked) && (
        <div className="flex gap-2 border-b px-4 py-3 text-[12px] text-muted-foreground">
          <Lock className="mt-0.5 size-3.5 shrink-0" />
          <span>Your identity provider manages the {membersLocked && ownersLocked ? "members and owners" : membersLocked ? "members" : "owners"} of this team.</span>
        </div>
      )}
      {!members ? <div className="flex justify-center p-6"><Spinner /></div> : (
        <div className="divide-y">
          {members.map((m) => (
            <div key={m.userId} className={cn("flex items-center gap-2 px-4 py-2", m.disabled && "opacity-50")}>
              <div className="min-w-0 flex-1"><div className="truncate">{m.name}</div><div className="truncate text-[11px] text-muted-foreground">{m.email}</div></div>
              {isOwner && !ownersLocked ? (
                <EnumSelect type={TeamRole} options={[[TeamRole.MEMBER, "Member"], [TeamRole.ADMIN, "Owner"]]} value={m.role} onChange={(role) => set(m.userId, role)} className="w-28" aria-label={`Role of ${m.name}`} />
              ) : <Badge tone={m.role === TeamRole.ADMIN ? "solid" : "neutral"}>{m.role === TeamRole.ADMIN ? "Owner" : "Member"}</Badge>}
              {isOwner && !membersLocked && <Button variant="ghost" size="icon" aria-label={`Remove ${m.name}`} onClick={() => set(m.userId)}><Trash2 /></Button>}
            </div>
          ))}
          {members.length === 0 && <Empty title="No members" />}
        </div>
      )}
      {isOwner && !membersLocked && (
        <div className="border-t p-4">
          <PersonSelect label="Add member" placeholder="Add a member…" onPick={(id) => set(id, TeamRole.MEMBER)} exclude={(u) => !!members?.some((m) => m.userId === u.id)} />
        </div>
      )}
    </Card>
  );
}
