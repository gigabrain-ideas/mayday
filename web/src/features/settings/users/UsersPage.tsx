import { useState } from "react";
import { Plus, Users } from "lucide-react";
import { OrgRole, TeamRole, UserPageSchema, type User } from "@/gen/mayday/v1/identity_pb";
import { create } from "@bufbuild/protobuf";
import { rpc } from "@/lib/api";
import { enumLabel } from "@/lib/enums";
import { useQuery } from "@/lib/hooks";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { Badge, Button, Card, Dialog, Empty, EnumSelect, Input, Spinner, Table, Td, Th } from "@/components/ui";
import { AgentAdminCard } from "@/features/settings/users/AgentAdminCard";
import { type UserChange, UserTeams } from "@/features/settings/users/UserTeams";

const ORG_ROLES: [OrgRole, string][] = [[OrgRole.VIEWER, "Viewer"], [OrgRole.MEMBER, "Member"], [OrgRole.ADMIN, "Admin"]];

export function UsersPage() {
  const { isAdmin, teams, user, reloadDirectory } = useSession();
  const toast = useToast();
  const [q, setQ] = useState("");
  const search = isAdmin || q.trim().length >= 2;
  const { data, reload } = useQuery(
    () => search ? rpc.users.listUsers({ limit: 200, q: q.trim() || undefined }) : Promise.resolve(create(UserPageSchema)), [q, search]);
  const [editing, setEditing] = useState<User | null>(null);
  const [invite, setInvite] = useState({ email: "", name: "", role: OrgRole.MEMBER });
  const update = async (id: string, change: UserChange) => {
    try { await rpc.users.updateUser({ id, ...change }); reload(); reloadDirectory(); } catch (e) { toast.error(e); }
  };
  return (
    <div className="space-y-4">
      <AgentAdminCard />
      <div className="flex flex-wrap gap-2">
        <Input value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search by name or email" className="w-72" />
        {isAdmin && (
          <form className="ml-auto flex flex-wrap gap-2" onSubmit={async (e) => {
            e.preventDefault();
            try { await rpc.users.createUser(invite); setInvite({ email: "", name: "", role: OrgRole.MEMBER }); reload(); reloadDirectory(); } catch (err) { toast.error(err); }
          }}>
            <Input type="email" value={invite.email} onChange={(e) => setInvite({ ...invite, email: e.target.value })} placeholder="email@company.com" required className="w-56" />
            <EnumSelect type={OrgRole} options={ORG_ROLES} value={invite.role} onChange={(role) => setInvite({ ...invite, role })} className="w-32" />
            <Button type="submit" variant="outline"><Plus /> Add user</Button>
          </form>
        )}
      </div>
      <p className="text-[12px] text-muted-foreground">Users from single sign-on are created at their first login. Viewers can read. Members can manage incidents and start agents. Admins configure everything and enforce settings.</p>
      <Card>
        {!search ? <Empty icon={<Users />} title="Find a person">Start typing a name or email.</Empty> : !data ? <div className="flex justify-center p-10"><Spinner /></div> : (
          <Table>
            <thead><tr><Th>Name</Th><Th>Email</Th><Th>Role</Th><Th>Teams</Th><Th /></tr></thead>
            <tbody>
              {data.items.map((u) => (
                <tr key={u.id} className={u.disabled ? "opacity-50" : ""}>
                  <Td>{u.name}</Td>
                  <Td className="text-muted-foreground">{u.email}</Td>
                  <Td>
                    {isAdmin && u.id !== user.id ? (
                      <EnumSelect type={OrgRole} options={ORG_ROLES} value={u.orgRole} onChange={(role) => update(u.id, { role })} className="w-32" aria-label="Role" />
                    ) : <Badge tone={u.orgRole === OrgRole.ADMIN ? "solid" : "neutral"}>{enumLabel(OrgRole, u.orgRole)}</Badge>}
                  </Td>
                  <Td className="text-muted-foreground">
                    {Object.entries(u.teams).map(([t, r]) => `${teams.find((x) => x.id === t)?.name ?? "?"}${r === TeamRole.ADMIN ? " (admin)" : ""}`).join(", ") || "—"}
                  </Td>
                  <Td className="text-right">{isAdmin && <Button size="sm" variant="ghost" onClick={() => setEditing(u)}><Users /> Teams</Button>}</Td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
      <Dialog open={!!editing} onOpenChange={(o) => !o && setEditing(null)}>
        {editing && <UserTeams key={editing.id} user={editing} onSave={(change) => { update(editing.id, change); setEditing(null); }} />}
      </Dialog>
    </div>
  );
}
