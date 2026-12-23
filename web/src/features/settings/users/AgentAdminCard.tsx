import { rpc } from "@/lib/api";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { Card, Switch } from "@/components/ui";

export function AgentAdminCard() {
  const { me, user, reloadMe } = useSession();
  const toast = useToast();
  const orgAllowed = me.agentAdminOrgAllowed;
  const on = user.allowAgentAdmin;
  return (
    <Card className="p-4 xl:col-span-2">
      <div className="flex items-start gap-4">
        <div className="flex-1 space-y-1">
          <div className="eyebrow">Agents and your admin rights</div>
          <p>When this is on and an agent exchanges your token, the agent keeps your admin scope. It can then change settings, users and roles as you.</p>
          <p className="text-[12px] text-muted-foreground">
            {orgAllowed
              ? on ? "On. Turn it off when you do not need it." : "Off. Agents get read and write access only."
              : "The organization does not allow it. An administrator can change this in Policies (Admin rights through token exchange). When the organization turns it off, everyone must opt in again."}
          </p>
        </div>
        <Switch
          aria-label="Let agents keep my admin scope"
          checked={on}
          disabled={!orgAllowed && !on}
          onCheckedChange={(allow) => rpc.users.setAgentAdmin({ allow }).then(reloadMe).catch(toast.error)}
        />
      </div>
    </Card>
  );
}
