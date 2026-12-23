import { CircleAlert, CircleCheck, CircleDot, TriangleAlert } from "lucide-react";
import { RunStatus } from "@/gen/mayday/v1/agents_pb";
import { AlertStatus } from "@/gen/mayday/v1/alerting_pb";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { IncidentStatus } from "@/gen/mayday/v1/incidents_pb";
import { enumLabel } from "@/lib/enums";
import { Badge } from "@/components/ui";

/** Severity is signalled by color and by an icon, never by color alone. */
export function SeverityBadge({ severity }: { severity: Severity }) {
  if (severity === Severity.SEV1) return <Badge tone="critical"><CircleAlert />SEV1</Badge>;
  if (severity === Severity.SEV2) return <Badge tone="critical"><TriangleAlert />SEV2</Badge>;
  if (severity === Severity.SEV3) return <Badge tone="warning"><TriangleAlert />SEV3</Badge>;
  return <Badge tone="outline">{Severity[severity]}</Badge>;
}

export function IncidentStatusBadge({ status }: { status: IncidentStatus }) {
  if (status === IncidentStatus.RESOLVED || status === IncidentStatus.CLOSED) return <Badge tone="success"><CircleCheck />{enumLabel(IncidentStatus, status)}</Badge>;
  if (status === IncidentStatus.INVESTIGATING) return <Badge tone="warning"><CircleDot />{enumLabel(IncidentStatus, status)}</Badge>;
  return <Badge tone="neutral"><CircleDot />{enumLabel(IncidentStatus, status)}</Badge>;
}

export function AlertStatusBadge({ status }: { status: AlertStatus }) {
  if (status === AlertStatus.RESOLVED) return <Badge tone="success"><CircleCheck />Resolved</Badge>;
  if (status === AlertStatus.FIRING) return <Badge tone="critical"><CircleAlert />Firing</Badge>;
  return <Badge tone="warning"><CircleDot />Acknowledged</Badge>;
}

export function RunStatusBadge({ status }: { status: RunStatus }) {
  if (status === RunStatus.SUCCEEDED) return <Badge tone="success"><CircleCheck />Done</Badge>;
  if (status === RunStatus.FAILED) return <Badge tone="critical"><CircleAlert />Failed</Badge>;
  if (status === RunStatus.CANCELLED) return <Badge tone="outline">Cancelled</Badge>;
  if (status === RunStatus.REJECTED) return <Badge tone="outline">Rejected</Badge>;
  if (status === RunStatus.AWAITING_APPROVAL) return <Badge tone="warning"><CircleDot />Needs approval</Badge>;
  return <Badge tone="warning"><CircleDot className="animate-pulse" />{enumLabel(RunStatus, status)}</Badge>;
}
