import { MessageSquarePlus } from "lucide-react";
import { ChangeRequestStatus, Scope, type ChangeRequest } from "@/gen/mayday/v1/policy_pb";
import { items, rpc } from "@/lib/api";
import { enumLabel } from "@/lib/enums";
import { useLiveQuery } from "@/lib/hooks";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { ago } from "@/lib/utils";
import { Badge, Button, Card, Empty, Spinner } from "@/components/ui";

export function ChangeRequestsPage() {
  const { isAdmin, teamName, projects } = useSession();
  const toast = useToast();
  const { data, reload } = useLiveQuery(() => items(rpc.policy.listChangeRequests({})), [], ["change_request.*"]);
  const scopeName = (c: ChangeRequest) => c.scope === Scope.ORG ? "Organization" : c.scope === Scope.TEAM ? teamName(c.scopeId) : projects.find((p) => p.id === c.scopeId)?.name ?? c.scopeId;
  const decide = async (id: string, approve: boolean) => {
    try { await rpc.policy.decideChange({ id, approve, note: "" }); reload(); } catch (e) { toast.error(e); }
  };
  if (!data) return <div className="flex justify-center p-10"><Spinner /></div>;
  if (data.length === 0) return <Card><Empty icon={<MessageSquarePlus />} title="No change requests">When a setting is locked, people can request a change. Requests appear here.</Empty></Card>;
  return (
    <Card className="divide-y">
      {data.map((c) => (
        <div key={c.id} className="flex flex-wrap items-center gap-3 px-5 py-4">
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-2">
              <code>{c.key}</code> → <strong>{c.proposedValue}</strong>
              <span className="text-muted-foreground">for {scopeName(c)}</span>
              <Badge tone={c.status === ChangeRequestStatus.APPROVED ? "success" : c.status === ChangeRequestStatus.REJECTED ? "critical" : "warning"}>{enumLabel(ChangeRequestStatus, c.status)}</Badge>
            </div>
            <p className="mt-1 text-muted-foreground">“{c.reason}” — {c.requestedBy?.name}, {ago(c.createdAt)}{c.decidedBy ? ` · decided by ${c.decidedBy.name}` : ""}</p>
          </div>
          {isAdmin && c.status === ChangeRequestStatus.PENDING && (
            <div className="flex gap-2"><Button size="sm" variant="ghost" onClick={() => decide(c.id, false)}>Reject</Button><Button size="sm" onClick={() => decide(c.id, true)}>Approve</Button></div>
          )}
        </div>
      ))}
    </Card>
  );
}
