import { useState } from "react";
import { OrgRole, TeamRole, type User } from "@/gen/mayday/v1/identity_pb";
import { useSession } from "@/lib/session";
import { Button, DialogContent, EnumSelect } from "@/components/ui";

export interface UserChange { role?: OrgRole; teams?: Record<string, TeamRole>; replaceTeams?: boolean; disabled?: boolean }
const TEAM_ROLES: [TeamRole, string][] = [[TeamRole.UNSPECIFIED, "Not a member"], [TeamRole.MEMBER, "Member"], [TeamRole.ADMIN, "Team admin"]];

/** The teams of one person, and the switch that disables the account. */
export function UserTeams({ user, onSave }: { user: User; onSave: (change: UserChange) => void }) {
  const { teams } = useSession();
  const [roles, setRoles] = useState(user.teams);
  return (
    <DialogContent title={`Teams of ${user.name}`} description="Team admins manage settings of their team.">
      <div className="space-y-2">
        {teams.map((t) => (
          <div key={t.id} className="flex items-center justify-between gap-3">
            <span>{t.name}</span>
            <EnumSelect type={TeamRole} options={TEAM_ROLES} value={roles[t.id] ?? TeamRole.UNSPECIFIED} className="w-36" aria-label={`Role in ${t.name}`}
              onChange={(role) => {
                const next = { ...roles };
                if (role) next[t.id] = role; else delete next[t.id];
                setRoles(next);
              }} />
          </div>
        ))}
        <div className="flex justify-between gap-2 pt-4">
          <Button variant="destructive" size="sm" onClick={() => onSave({ disabled: !user.disabled })}>{user.disabled ? "Enable account" : "Disable account"}</Button>
          <Button onClick={() => onSave({ teams: roles, replaceTeams: true })}>Save</Button>
        </div>
      </div>
    </DialogContent>
  );
}
