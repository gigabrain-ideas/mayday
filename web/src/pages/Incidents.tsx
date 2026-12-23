import { useCallback, useState } from "react";
import { Link, useNavigate } from "react-router";
import { Plus, Search, Siren } from "lucide-react";
import { timestampNow } from "@bufbuild/protobuf/wkt";
import { Severity } from "@/gen/mayday/v1/common_pb";
import type { Incident, IncidentPage } from "@/gen/mayday/v1/incidents_pb";
import { rpc } from "@/lib/api";
import { enumValues, SEVERITIES } from "@/lib/enums";
import { useLive, useQuery, useSpreadReload } from "@/lib/hooks";
import { RELOAD_SPREAD } from "@/lib/live";
import { useUrlFilters } from "@/lib/params";
import { useUserName } from "@/lib/people";
import { patchIncidents } from "@/lib/patch";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { ago, between, cn, fromLocalInput } from "@/lib/utils";
import { Button, Card, Dialog, DialogContent, Empty, Field, Input, MultiSelect, EnumSelect, Spinner, Table, Td, Textarea, Th } from "@/components/ui";
import { DictateButton } from "@/components/DictateButton";
import { IncidentStatusBadge, SeverityBadge } from "@/components/badges";
import { LoadFailed } from "@/components/LoadFailed";
import { PageHeader } from "@/components/PageHeader";
import { PersonSelect } from "@/components/PersonSelect";

export function IncidentsPage() {
  const filters = useUrlFilters();
  const { teams, teamName, canWrite } = useSession();
  const nav = useNavigate();
  const toast = useToast();
  const scope = filters.get("scope") ?? "open";
  const severity = enumValues(Severity, filters.list("severity") ?? []);
  const team = filters.list("team") ?? [];
  const [q, setQ] = useState(filters.get("q") ?? "");
  const [extra, setExtra] = useState<Incident[]>([]);
  const [cursor, setCursor] = useState<string | undefined>();
  const filter = { open: scope === "open", severity, team, q: filters.get("q") || undefined, limit: 50 };
  const list = (cursor?: string) => rpc.incidents.listIncidents({ ...filter, cursor });
  const { data, error, loading, reload, update } = useQuery(() => list(), [JSON.stringify(filter)]);
  const reloadLater = useSpreadReload(useCallback(() => { setExtra([]); reload(); }, [reload, setExtra]));
  // Each incident event carries the row: the list patches itself. It reloads after events were lost, with more pages loaded, or with a
  // text search. Timeline entries change no column of this list.
  useLive({ types: ["incident.created", "incident.updated"] }, (t) => t.startsWith("incident.") && t !== "incident.timeline", (e) => {
    const patch = (page: IncidentPage) => patchIncidents(page, e.item, { open: filter.open, severity, teamIds: team, q: filter.q });
    // Events can arrive faster than renders: each patch builds on the previous one.
    if (e.type.startsWith("incident.") && data && !extra.length && patch(data)) update((page) => patch(page) ?? page);
    else reloadLater();
  }, RELOAD_SPREAD, true);

  const set = (k: string, v: string | string[]) => {
    filters.set(k, v);
    setExtra([]);
  };

  const items = [...(data?.items ?? []), ...extra];
  const userName = useUserName(items.map((i) => i.commanderId));
  const next = extra.length ? cursor : data?.nextCursor;
  const more = async () => {
    try {
      const p = await list(next);
      setExtra((e) => [...e, ...p.items]);
      setCursor(p.nextCursor);
    } catch (e) { toast.error(e); }
  };

  return (
    <>
      <PageHeader title="Incidents" eyebrow={`${items.length}${next ? "+" : ""} ${scope === "open" ? "open" : "total"}`} actions={canWrite && <DeclareIncident />} />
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
        {error ? <LoadFailed what="incidents" error={error} onRetry={reload} /> : loading && !data ? (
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
        {next && <div className="flex justify-center border-t p-3"><Button variant="ghost" size="sm" onClick={more}>Load more</Button></div>}
      </Card>
    </>
  );
}

function DeclareIncident() {
  const { teams } = useSession();
  const nav = useNavigate();
  const toast = useToast();
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [form, setForm] = useState({ title: "", description: "", severity: Severity.SEV2, teamIds: [] as string[], commanderId: "", impactStartedAt: "" });

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (form.teamIds.length === 0) return toast.show("Select at least one responder team.", "error");
    setBusy(true);
    try {
      const inc = await rpc.incidents.declareIncident({
        ...form, commanderId: form.commanderId || undefined, impactStartedAt: fromLocalInput(form.impactStartedAt),
      });
      setOpen(false);
      nav(`/incidents/${inc.key}`);
    } catch (err) {
      toast.error(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <Button onClick={() => setOpen(true)}><Plus /> Declare incident</Button>
      <DialogContent title="Declare an incident" description="Tell responders what is happening. You can change everything later.">
        <form onSubmit={submit} className="space-y-4">
          <Field label="Title"><Input value={form.title} onChange={(e) => setForm({ ...form, title: e.target.value })} placeholder="Checkout returns errors" required autoFocus /></Field>
          <Field label="What is happening">
            <div className="flex gap-2">
              <Textarea value={form.description} onChange={(e) => setForm({ ...form, description: e.target.value })} placeholder="Symptoms, scope, first observations" />
              <DictateButton onText={(t) => setForm((f) => ({ ...f, description: (f.description ? f.description + " " : "") + t }))} />
            </div>
          </Field>
          <div className="grid grid-cols-2 gap-3">
            <Field label="Severity">
              <EnumSelect type={Severity} options={SEVERITIES.map((s) => [s, Severity[s]])} value={form.severity} onChange={(severity) => setForm({ ...form, severity })} />
            </Field>
            <Field label="Impact started">
              <Input type="datetime-local" value={form.impactStartedAt} onChange={(e) => setForm({ ...form, impactStartedAt: e.target.value })} />
            </Field>
          </div>
          <Field label="Responder teams">
            <MultiSelect label="Teams" allLabel="Select" value={form.teamIds} onChange={(v) => setForm({ ...form, teamIds: v })} options={teams.map((t) => ({ value: t.id, label: t.name }))} />
          </Field>
          <Field label="Incident commander">
            <PersonSelect label="Incident commander" placeholder="Not assigned" value={form.commanderId} onPick={(id) => setForm({ ...form, commanderId: id })} />
          </Field>
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setOpen(false)}>Cancel</Button>
            <Button type="submit" disabled={busy}>{busy ? <Spinner /> : <Siren />} Declare</Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}
