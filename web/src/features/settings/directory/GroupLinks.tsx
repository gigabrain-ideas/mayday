import { useState } from "react";
import type { Team } from "@/gen/mayday/v1/directory_pb";
import { rpc } from "@/lib/api";
import { useToast } from "@/lib/toast";
import { Button, DialogContent, Field, Input } from "@/components/ui";

export function GroupLinks({ team, onDone }: { team: Team; onDone: () => void }) {
  const toast = useToast();
  const [members, setMembers] = useState(team.memberGroups.join(", "));
  const [owners, setOwners] = useState(team.ownerGroups.join(", "));
  const list = (s: string) => s.split(",").map((x) => x.trim()).filter(Boolean);
  return (
    <DialogContent title={`Groups of ${team.name}`} description="Members of these identity provider groups (from the sign-in groups claim or SCIM) are the team members and owners. Linked groups lock manual changes.">
      <form className="space-y-4" onSubmit={async (e) => {
        e.preventDefault();
        try {
          await rpc.directory.updateTeam({ id: team.id, name: team.name, description: team.description, replaceGroups: true, memberGroups: list(members), ownerGroups: list(owners) });
          onDone();
        } catch (err) { toast.error(err); }
      }}>
        <Field label="Member groups" hint="Group ids or names, separated by commas. Entra ID sends group object ids by default.">
          <Input value={members} onChange={(e) => setMembers(e.target.value)} placeholder="0b5e1c2a-…, oncall-payments" />
        </Field>
        <Field label="Owner groups" hint="Members of these groups are team owners. They are team members too.">
          <Input value={owners} onChange={(e) => setOwners(e.target.value)} placeholder="oncall-payments-owners" />
        </Field>
        <Button type="submit" className="w-full">Save links</Button>
      </form>
    </DialogContent>
  );
}
