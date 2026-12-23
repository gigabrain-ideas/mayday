import { useState } from "react";
import { Link, useNavigate } from "react-router";
import { Search, Siren } from "lucide-react";
import { timestampNow } from "@bufbuild/protobuf/wkt";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { enumValues, SEVERITIES } from "@/lib/enums";
import { useUrlFilters } from "@/lib/params";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";
import { ago, between, cn } from "@/lib/utils";
import { Button, Card, Empty, Input, MultiSelect, Spinner, Table, Td, Th } from "@/components/ui";
import { IncidentStatusBadge, SeverityBadge } from "@/components/badges";
import { LoadFailed } from "@/components/LoadFailed";
import { PageHeader } from "@/components/PageHeader";
import { useIncidentList } from "@/features/incidents/useIncidentList";
import { DeclareIncident } from "@/features/incidents/DeclareIncident";

export function IncidentsPage() {
  const filters = useUrlFilters();
  const { teams, teamName, canWrite } = useSession();
  const nav = useNavigate();
  const scope = filters.get("scope") ?? "open";
  const severity = enumValues(Severity, filters.list("severity") ?? []);
  const team = filters.list("team") ?? [];
  const [q, setQ] = useState(filters.get("q") ?? "");
  const filter = { open: scope === "open", severity, team, q: filters.get("q") || undefined };
  const { items, error, loading, reload, more, forgetMore } = useIncidentList(filter);
  const userName = useUserName(items.map((i) => i.commanderId));
  const set = (k: string, v: string | string[]) => {
    filters.set(k, v);
    forgetMore();
  };

  return (
    <>
      <PageHeader title="Incidents" eyebrow={`${items.length}${more ? "+" : ""} ${scope === "open" ? "open" : "total"}`} actions={canWrite && <DeclareIncident />} />
      <div className="mb-4 flex flex-wrap items-center gap-2">
        <div className="inline-flex rounded-full border bg-card p-0.5">
          {["open", "all"].map((s) => (
            <button key={s} onClick={() => set("scope", s === "open" ? "" : s)}
              className={cn("h-8 rounded-full px-4 text-[11.5px] font-medium uppercase tracking-wider", scope === s ? "bg-primary text-primary-foreground" : "text-muted-foreground hover:text-foreground")}>
              {s}
            </button>
          ))}
        </div>
        <MultiSelect label="Severity" value={severity} onChange={(v) => set("severity", v.map((s) => Severity[s]))} options={SEVERITIES.map((s) => ({ value: s, label: Severity[s] }))} />
        <MultiSelect label="Team" value={team} onChange={(v) => set("team", v)} options={teams.map((t) => ({ value: t.id, label: t.name }))} />
        <form className="relative ml-auto w-full sm:w-72" onSubmit={(e) => { e.preventDefault(); set("q", q); }}>
          <Search className="absolute left-3 top-2.5 size-4 text-muted-foreground" />
          <Input value={q} onChange={(e) => setQ(e.target.value)} onBlur={() => set("q", q)} placeholder="Search key or title" className="pl-9" />
        </form>
      </div>
      <Card>
        {error ? <LoadFailed what="incidents" error={error} onRetry={reload} /> : loading ? (
          <div className="flex justify-center p-10"><Spinner /></div>
        ) : items.length === 0 ? (
          <Empty icon={<Siren />} title={scope === "open" ? "No open incidents" : "No incidents match"}>
            {scope === "open" ? "All clear. Incidents appear here when someone declares one or a severe alert fires." : "Change the filters to see more."}
          </Empty>
        ) : (
          <Table>
            <thead>
              <tr><Th>Key</Th><Th>Title</Th><Th>Severity</Th><Th>Status</Th><Th className="hidden lg:table-cell">Teams</Th><Th className="hidden md:table-cell">Commander</Th><Th>Reported</Th><Th className="hidden md:table-cell">Duration</Th></tr>
            </thead>
            <tbody>
              {items.map((i) => (
                <tr key={i.id} onClick={() => nav(`/incidents/${i.key}`)} className="cursor-pointer transition-colors hover:bg-accent/60">
                  <Td className="whitespace-nowrap font-medium"><Link to={`/incidents/${i.key}`} onClick={(e) => e.stopPropagation()}>{i.key}</Link></Td>
                  <Td className="max-w-[28rem]"><span className="line-clamp-1">{i.title}</span></Td>
                  <Td><SeverityBadge severity={i.severity} /></Td>
                  <Td><IncidentStatusBadge status={i.status} /></Td>
                  <Td className="hidden text-muted-foreground lg:table-cell">{i.teamIds.map(teamName).join(", ")}</Td>
                  <Td className="hidden text-muted-foreground md:table-cell">{userName(i.commanderId)}</Td>
                  <Td className="whitespace-nowrap text-muted-foreground">{ago(i.reportedAt)}</Td>
                  <Td className="hidden whitespace-nowrap text-muted-foreground md:table-cell">{between(i.impactStartedAt ?? i.reportedAt, i.resolvedAt ?? timestampNow())}</Td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
        {more && <div className="flex justify-center border-t p-3"><Button variant="ghost" size="sm" onClick={more}>Load more</Button></div>}
      </Card>
    </>
  );
}
