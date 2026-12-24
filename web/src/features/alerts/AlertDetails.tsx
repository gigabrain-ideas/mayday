import type { Alert } from "@/gen/mayday/v1/alerting_pb";
import { ActorKind } from "@/gen/mayday/v1/common_pb";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";
import { dateTime } from "@/lib/utils";
import { Badge, Card, CardHeader } from "@/components/ui";

export function AlertDetails({ alert: a }: { alert: Alert }) {
  const { teamName } = useSession();
  const userName = useUserName([a.resolvedBy?.kind === ActorKind.USER ? a.resolvedBy.id : undefined]);
  return (
    <Card>
      <CardHeader title="Details" />
      <div className="divide-y px-4 py-2 text-[12.5px]">
        {[["Teams", a.teamIds.map(teamName).join(", ")], ["Source", a.source], ["First seen", dateTime(a.firstSeenAt)], ["Last seen", dateTime(a.lastSeenAt)],
          ["Resolved", dateTime(a.resolvedAt)], ["Resolved by", a.resolvedBy ? a.resolvedBy.kind === ActorKind.USER ? userName(a.resolvedBy.id) : a.resolvedBy.name : "—"], ["Fingerprint", a.fingerprint.slice(0, 16)]].map(([k, v]) => (
          <div key={k} className="flex justify-between gap-3 py-1.5"><span className="eyebrow">{k}</span><span>{v}</span></div>
        ))}
      </div>
      {Object.keys(a.labels).length > 0 && (
        <div className="flex flex-wrap gap-1 border-t p-4">{Object.entries(a.labels).map(([k, v]) => <Badge key={k} tone="outline">{k}={v}</Badge>)}</div>
      )}
    </Card>
  );
}
