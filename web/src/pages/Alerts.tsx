import { useNavigate } from "react-router";
import { BellOff } from "lucide-react";
import { AlertStatus, type AlertPage } from "@/gen/mayday/v1/alerting_pb";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { rpc } from "@/lib/api";
import { enumLabel, enumValues, SEVERITIES } from "@/lib/enums";
import { useLive, useQuery, useSpreadReload } from "@/lib/hooks";
import { RELOAD_SPREAD } from "@/lib/live";
import { useUrlFilters } from "@/lib/params";
import { patchAlerts } from "@/lib/patch";
import { useSession } from "@/lib/session";
import { ago } from "@/lib/utils";
import { Card, Empty, MultiSelect, Spinner, Table, Td, Th } from "@/components/ui";
import { AlertStatusBadge, SeverityBadge } from "@/components/badges";
import { LoadFailed } from "@/components/LoadFailed";
import { PageHeader } from "@/components/PageHeader";

export function AlertsPage() {
  const filters = useUrlFilters();
  const nav = useNavigate();
  const { teams, teamName } = useSession();
  const status = enumValues(AlertStatus, filters.list("status") ?? ["FIRING", "ACKNOWLEDGED"]);
  const severity = enumValues(Severity, filters.list("severity") ?? []);
  const team = filters.list("team") ?? [];
  const { data, error, loading, reload, update } = useQuery(() => rpc.alerts.listAlerts({ status, severity, team, limit: 100 }), [status.join(), severity.join(), team.join()]);
  const reloadLater = useSpreadReload(reload);
  // Each alert event carries the row: the list patches itself. It reloads after events were lost or for an event without a row.
  // Escalation events (alert.paged, alert.page_failed, alert.escalation_exhausted) change no column of this list.
  useLive({ types: ["alert.created", "alert.updated"] }, (t) => t === "alert.created" || t === "alert.updated", (e) => {
    const patch = (page: AlertPage) => patchAlerts(page, e.item, { status, severity, teamIds: team });
    // Events can arrive faster than renders: each patch builds on the previous one.
    if (e.type.startsWith("alert.") && data && patch(data)) update((page) => patch(page) ?? page);
    else reloadLater();
  }, RELOAD_SPREAD, true);

  return (
    <>
      <PageHeader title="Alerts" eyebrow={error ? "Not loaded" : data ? `${data.items.length} shown` : "Loading"} />
      <div className="mb-4 flex flex-wrap gap-2">
        <MultiSelect label="Status" value={status} onChange={(v) => filters.set("status", v.map((s) => AlertStatus[s]), true)}
          options={[AlertStatus.FIRING, AlertStatus.ACKNOWLEDGED, AlertStatus.RESOLVED].map((s) => ({ value: s, label: enumLabel(AlertStatus, s) }))} />
        <MultiSelect label="Severity" value={severity} onChange={(v) => filters.set("severity", v.map((s) => Severity[s]), true)} options={SEVERITIES.map((s) => ({ value: s, label: Severity[s] }))} />
        <MultiSelect label="Team" value={team} onChange={(v) => filters.set("team", v, true)} options={teams.map((t) => ({ value: t.id, label: t.name }))} />
      </div>
      <Card>
        {error ? <LoadFailed what="alerts" error={error} onRetry={reload} /> : loading && !data ? <div className="flex justify-center p-10"><Spinner /></div> : !data?.items.length ? (
          <Empty icon={<BellOff />} title="No alerts">Send alerts with the API, the Alertmanager webhook or the MCP tool <code>send_alert</code>.</Empty>
        ) : (
          <Table>
            <thead><tr><Th>Alert</Th><Th>Severity</Th><Th>Status</Th><Th className="hidden md:table-cell">Team</Th><Th className="hidden md:table-cell">Source</Th><Th>Count</Th><Th>Last seen</Th></tr></thead>
            <tbody>
              {data.items.map((a) => (
                <tr key={a.id} onClick={() => nav(`/alerts/${a.id}`)} className="cursor-pointer transition-colors hover:bg-accent/60">
                  <Td className="max-w-[32rem]"><span className="line-clamp-1">{a.title}</span>{a.incidentId && <span className="eyebrow">linked to incident</span>}</Td>
                  <Td><SeverityBadge severity={a.severity} /></Td>
                  <Td><AlertStatusBadge status={a.status} /></Td>
                  <Td className="hidden text-muted-foreground md:table-cell">{a.teamIds.map(teamName).join(", ")}</Td>
                  <Td className="hidden text-muted-foreground md:table-cell">{a.source}</Td>
                  <Td className="text-muted-foreground">×{String(a.count)}</Td>
                  <Td className="whitespace-nowrap text-muted-foreground">{ago(a.lastSeenAt)}</Td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
    </>
  );
}
