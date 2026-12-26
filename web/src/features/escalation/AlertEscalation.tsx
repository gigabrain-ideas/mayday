import { ChevronsUp } from "lucide-react";
import { Code } from "@connectrpc/connect";
import type { Alert } from "@/gen/mayday/v1/alerting_pb";
import { EscalationStatus } from "@/gen/mayday/v1/escalation_pb";
import { rpc } from "@/lib/api";
import { useLive, useQuery } from "@/lib/hooks";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { ago, dateTime } from "@/lib/utils";
import { LoadFailed } from "@/components/LoadFailed";
import { Badge, Button, Card, CardHeader, Spinner } from "@/components/ui";

const STATUS_TONE: Record<EscalationStatus, "warning" | "neutral" | "success" | "critical" | "outline"> = {
  [EscalationStatus.UNSPECIFIED]: "outline", [EscalationStatus.ACTIVE]: "warning", [EscalationStatus.ACKNOWLEDGED]: "neutral",
  [EscalationStatus.RESOLVED]: "success", [EscalationStatus.EXHAUSTED]: "critical", [EscalationStatus.CANCELLED]: "outline",
};

export function AlertEscalation({ alert }: { alert: Alert }) {
  const { canWrite } = useSession();
  const toast = useToast();
  const esc = useQuery(() => rpc.escalation.getEscalation({ id: alert.id }), [alert.id]);
  useLive({ subject: alert.id }, (t, sid) => t.startsWith("alert.") && sid === alert.id, esc.reload);
  const policy = useQuery(esc.data ? () => rpc.escalation.getPolicy({ id: esc.data!.policyId }) : null, [esc.data?.policyId]);
  const e = esc.data;
  const userName = useUserName((e?.pages ?? []).flatMap((p) => p.userIds));
  const escalate = async () => {
    try { esc.setData(await rpc.escalation.escalateNow({ id: alert.id })); } catch (err) { toast.error(err); }
  };
  return (
    <Card>
      <CardHeader title="Escalation" action={canWrite && alert.waitsForHuman &&
        <Button size="sm" variant="outline" onClick={escalate}><ChevronsUp /> Escalate now</Button>} />
      {esc.loading && !e && !esc.error ? <div className="flex justify-center p-6"><Spinner /></div> : !e && esc.error?.code !== Code.NotFound ? <LoadFailed what="escalation" error={esc.error} onRetry={esc.reload} /> : !e ? (
        <p className="px-4 py-4 text-[12.5px] text-muted-foreground">Nobody was paged. The team has no default policy, or the severity is below the paging threshold.</p>
      ) : (
        <div className="space-y-3 p-4">
          <div className="flex flex-wrap items-center gap-2 text-[12px]">
            <Badge tone={STATUS_TONE[e.status]}>{EscalationStatus[e.status].toLowerCase()}</Badge>
            <span className="text-muted-foreground">{policy.data?.name ?? (policy.error?.code === Code.NotFound ? "Deleted policy" : "…")}</span>
          </div>
          {e.status === EscalationStatus.ACTIVE && e.nextAt && <div className="text-[12px] text-muted-foreground">Next level at {dateTime(e.nextAt)} unless acknowledged</div>}
          <ol className="space-y-2">
            {[...e.pages].reverse().map((p, i) => (
              <li key={i} className="text-[12.5px]">
                <div className="flex gap-2">
                  <span className="eyebrow">Level {p.level}{p.cycle > 0 && ` · cycle ${p.cycle + 1}`}</span>
                  {p.manual && <Badge tone="outline">Manual</Badge>}
                  {p.failed && <Badge tone="critical">Not delivered</Badge>}
                  <span className="ml-auto text-muted-foreground">{ago(p.at)}</span>
                </div>
                <div>{p.userIds.length ? p.userIds.map(userName).join(", ") : <Badge tone="critical">Nobody reached</Badge>}</div>
              </li>
            ))}
          </ol>
        </div>
      )}
    </Card>
  );
}
