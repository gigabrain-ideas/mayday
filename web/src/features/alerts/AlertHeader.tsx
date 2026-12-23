import { Link } from "react-router";
import { BookOpen, Check, CheckCheck, ExternalLink } from "lucide-react";
import { AlertStatus, type Alert } from "@/gen/mayday/v1/alerting_pb";
import { useSession } from "@/lib/session";
import { Badge, Button } from "@/components/ui";
import { AlertStatusBadge, SeverityBadge } from "@/components/badges";
import { useAlert } from "@/features/alerts/useAlert";

export function AlertHeader({ alert: a, actions }: { alert: Alert; actions: ReturnType<typeof useAlert>["actions"] }) {
  const { canWrite } = useSession();
  return (
    <div className="mb-5">
      <div className="mb-2 flex flex-wrap items-center gap-2">
        <Link to="/alerts" className="eyebrow hover:text-foreground">Alerts</Link>
        <span className="eyebrow">/</span>
        <SeverityBadge severity={a.severity} />
        <AlertStatusBadge status={a.status} />
        {a.status === AlertStatus.ACKNOWLEDGED && a.waitsForHuman && <Badge tone="outline">By an agent · waiting for a person</Badge>}
        {a.status === AlertStatus.RESOLVED && a.waitsForHuman && <Badge tone="outline">Resolved by an agent · waiting for a person</Badge>}
        {a.status === AlertStatus.RESOLVED && a.resolvedUnderRunbook && <Badge tone="outline">Resolved under an approved runbook</Badge>}
        <Badge tone="outline">×{String(a.count)}</Badge>
      </div>
      <h1 className="text-[22px] font-light leading-snug tracking-tight">{a.title}</h1>
      {a.runbookUrl && !canWrite && (
        <div className="mt-4"><Button variant="outline" asChild><a href={a.runbookUrl} target="_blank" rel="noreferrer noopener"><BookOpen /> Runbook</a></Button></div>
      )}
      {canWrite && (
        <div className="mt-4 flex flex-wrap gap-2">
          {a.waitsForHuman && <Button onClick={() => actions.acknowledge()}><Check /> Acknowledge</Button>}
          {a.status !== AlertStatus.RESOLVED && <Button variant="outline" onClick={() => actions.resolve()}><CheckCheck /> Resolve</Button>}
          {a.runbookUrl && <Button variant="outline" asChild><a href={a.runbookUrl} target="_blank" rel="noreferrer noopener" onClick={actions.openRunbook}><BookOpen /> Runbook</a></Button>}
          {a.externalUrl && <Button variant="ghost" asChild><a href={a.externalUrl} target="_blank" rel="noreferrer noopener"><ExternalLink /> Source</a></Button>}
        </div>
      )}
    </div>
  );
}
