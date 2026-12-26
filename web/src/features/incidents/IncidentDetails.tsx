import type { Incident } from "@/gen/mayday/v1/incidents_pb";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";
import { between, dateTime, fromLocalInput, toLocalInput } from "@/lib/utils";
import { Badge, Card, CardHeader, Field, Input } from "@/components/ui";
import { PersonSelect } from "@/components/PersonSelect";
import type { Patch } from "@/features/incidents/useIncident";

export function IncidentDetails({ inc, patch }: { inc: Incident; patch: (b: Patch) => void }) {
  const { canWrite } = useSession();
  const userName = useUserName([inc.commanderId]);
  const row = (label: string, value: React.ReactNode) => (
    <div className="flex items-center justify-between gap-3 py-1.5"><span className="eyebrow">{label}</span><span className="text-right">{value}</span></div>
  );
  const timeField = (label: string, key: "impactStartedAt" | "impactEndedAt" | "discoveredAt") => (
    <Field label={label}>
      <Input type="datetime-local" value={toLocalInput(inc[key])} disabled={!canWrite} onChange={(e) => e.target.value && patch({ [key]: fromLocalInput(e.target.value) })} />
    </Field>
  );
  return (
    <Card>
      <CardHeader title="Details" />
      <div className="space-y-3 p-4">
        <Field label="Commander">
          <PersonSelect label="Commander" placeholder={inc.commanderId ? userName(inc.commanderId) : "Not assigned"} value={inc.commanderId} disabled={!canWrite}
            onPick={(id) => patch({ commanderId: id })} />
        </Field>
        {timeField("Impact started", "impactStartedAt")}
        {timeField("Discovered", "discoveredAt")}
        {timeField("Impact ended", "impactEndedAt")}
        <div className="divide-y border-t pt-2 text-[12.5px]">
          {row("Reported", dateTime(inc.reportedAt))}
          {row("Acknowledged", dateTime(inc.acknowledgedAt))}
          {row("Resolved", dateTime(inc.resolvedAt))}
          {row("Time to acknowledge", between(inc.reportedAt, inc.acknowledgedAt))}
          {row("Impact duration", between(inc.impactStartedAt ?? inc.reportedAt, inc.impactEndedAt ?? inc.resolvedAt))}
          {row("Declared by", inc.createdBy?.name)}
        </div>
        {Object.keys(inc.labels).length > 0 && (
          <div className="flex flex-wrap gap-1 pt-1">{Object.entries(inc.labels).map(([k, v]) => <Badge key={k} tone="outline">{k}={v}</Badge>)}</div>
        )}
      </div>
    </Card>
  );
}
