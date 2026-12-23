import { useState } from "react";
import { Link } from "react-router";
import { timestampFromDate, timestampNow } from "@bufbuild/protobuf/wkt";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { rpc } from "@/lib/api";
import { enumValues, SEVERITIES } from "@/lib/enums";
import { useQuery } from "@/lib/hooks";
import { useUrlFilters } from "@/lib/params";
import { useSession } from "@/lib/session";
import { cn, duration } from "@/lib/utils";
import { Card, CardHeader, Input, MultiSelect, Spinner, Table, Td, Th } from "@/components/ui";
import { LoadFailed } from "@/components/LoadFailed";
import { PageHeader } from "@/components/PageHeader";
import { SeverityBadge } from "@/components/badges";
import { Stat } from "@/features/reports/Stat";
import { Legend, DayChart } from "@/features/reports/DayChart";

const PERIODS = [
  { id: "7", label: "7 days" },
  { id: "30", label: "30 days" },
  { id: "90", label: "90 days" },
  { id: "custom", label: "Custom" },
];

/** Local midnight at the start of the day [iso] (YYYY-MM-DD) plus [plusDays]. */
function localDay(iso: string, plusDays = 0) {
  const [y, m, d] = iso.split("-").map(Number);
  return new Date(y, m - 1, d + plusDays);
}

/** The days of a custom period, or the last days until now. */
function range(period: string, from: string, to: string) {
  if (period === "custom" && from && to) return { from: timestampFromDate(localDay(from)), to: timestampFromDate(localDay(to, 1)) };
  const days = period === "custom" ? 30 : Number(period);
  return { from: timestampFromDate(new Date(Date.now() - days * 86_400_000)), to: timestampNow() };
}

export function ReportsPage() {
  const filters = useUrlFilters();
  const { set } = filters;
  const { teams } = useSession();
  const period = filters.get("period") ?? "30";
  const team = filters.list("team") ?? [];
  const severity = enumValues(Severity, filters.list("severity") ?? []);
  const [from, setFrom] = useState(filters.get("from") ?? "");
  const [to, setTo] = useState(filters.get("to") ?? "");
  const { data: r, loading, error, reload } = useQuery(() => rpc.reports.getReport({ team, severity, ...range(period, from, to) }), [team.join(), severity.join(), period, from, to]);

  return (
    <>
      <PageHeader title="Reports" eyebrow={team.length ? `${team.length} team${team.length > 1 ? "s" : ""}` : "All teams"} />
      <div className="mb-5 flex flex-wrap items-center gap-2">
        <div className="inline-flex rounded-full border bg-card p-0.5">
          {PERIODS.map((p) => (
            <button key={p.id} onClick={() => set("period", p.id === "30" ? "" : p.id)}
              className={cn("h-8 rounded-full px-3 text-[11.5px] font-medium uppercase tracking-wider", period === p.id ? "bg-primary text-primary-foreground" : "text-muted-foreground hover:text-foreground")}>
              {p.label}
            </button>
          ))}
        </div>
        {period === "custom" && (
          <>
            <Input type="date" value={from} onChange={(e) => { setFrom(e.target.value); set("from", e.target.value); }} className="w-40" aria-label="From" />
            <Input type="date" value={to} onChange={(e) => { setTo(e.target.value); set("to", e.target.value); }} className="w-40" aria-label="To" />
          </>
        )}
        <MultiSelect label="Teams" value={team} onChange={(v) => set("team", v)} options={teams.map((t) => ({ value: t.id, label: t.name }))} />
        <MultiSelect label="Severity" value={severity} onChange={(v) => set("severity", v.map((s) => Severity[s]))} options={SEVERITIES.map((s) => ({ value: s, label: Severity[s] }))} />
      </div>
      {error && !r ? <Card><LoadFailed what="report" error={error} onRetry={reload} /></Card> : !r ? <div className="flex justify-center p-16"><Spinner /></div> : (
        <div className={cn("space-y-5 transition-opacity duration-150", loading && "opacity-60")}>
          <div className="grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-6">
            <Stat label="Incidents" value={r.incidents} sub={`${r.open} open`} />
            <Stat label="Alerts" value={r.alerts} sub={`${r.alertsWithIncident} became incidents`} />
            <Stat label="Mean time to acknowledge" value={duration(r.mttaMinutes)} />
            <Stat label="Mean time to resolve" value={duration(r.mttrMinutes)} />
            <Stat label="Mean time to detect" value={duration(r.mttdMinutes)} />
            <Stat label="Postmortems published" value={r.postmortemsRequired ? `${Math.round((r.postmortemsPublished / r.postmortemsRequired) * 100)}%` : "—"}
              sub={`${r.postmortemsPublished} of ${r.postmortemsRequired} required`} alert={r.postmortemsOverdue > 0 ? `${r.postmortemsOverdue} overdue` : undefined} />
          </div>
          <Card>
            <CardHeader title="Incidents per day by severity" action={<Legend />} />
            <DayChart r={r} />
          </Card>
          <div className="grid gap-5 xl:grid-cols-2">
            <Card>
              <CardHeader title="By team" />
              <Table>
                <thead><tr><Th>Team</Th><Th className="text-right">Incidents</Th><Th className="text-right">Open</Th><Th className="text-right">Alerts</Th><Th className="text-right">MTTR</Th></tr></thead>
                <tbody>
                  {r.byTeam.map((t) => (
                    <tr key={t.teamId}><Td>{t.teamName}</Td><Td className="text-right">{t.incidents}</Td><Td className="text-right">{t.open}</Td><Td className="text-right">{t.alerts}</Td><Td className="text-right">{duration(t.mttrMinutes)}</Td></tr>
                  ))}
                  {r.byTeam.length === 0 && <tr><Td colSpan={5} className="text-center text-muted-foreground">No data in this period.</Td></tr>}
                </tbody>
              </Table>
            </Card>
            <Card>
              <CardHeader title="Longest incidents" />
              <Table>
                <thead><tr><Th>Key</Th><Th>Title</Th><Th>Severity</Th><Th className="text-right">Duration</Th></tr></thead>
                <tbody>
                  {r.longest.map((i) => (
                    <tr key={i.key}>
                      <Td className="whitespace-nowrap"><Link to={`/incidents/${i.key}`} className="hover:underline">{i.key}</Link></Td>
                      <Td className="max-w-64"><span className="line-clamp-1">{i.title}</span></Td>
                      <Td><SeverityBadge severity={i.severity} /></Td>
                      <Td className="text-right whitespace-nowrap">{duration(i.durationMinutes)}</Td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            </Card>
          </div>
        </div>
      )}
    </>
  );
}
