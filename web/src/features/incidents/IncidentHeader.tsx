import { useState } from "react";
import { Link } from "react-router";
import { FileText, Pencil } from "lucide-react";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { IncidentStatus, PostmortemStatus, type Incident } from "@/gen/mayday/v1/incidents_pb";
import { enumLabel, SEVERITIES } from "@/lib/enums";
import { useSession } from "@/lib/session";
import { Badge, Button, Input, MultiSelect, EnumSelect } from "@/components/ui";
import { IncidentStatusBadge, SeverityBadge } from "@/components/badges";
import type { Patch } from "@/features/incidents/useIncident";

const STATUSES = [IncidentStatus.INVESTIGATING, IncidentStatus.IDENTIFIED, IncidentStatus.MONITORING, IncidentStatus.RESOLVED, IncidentStatus.CLOSED];

export function IncidentHeader({ inc, patch }: { inc: Incident; patch: (b: Patch) => void }) {
  const { teams, canWrite } = useSession();
  const [editing, setEditing] = useState(false);
  return (
    <div className="mb-5">
      <div className="mb-2 flex flex-wrap items-center gap-2">
        <Link to="/incidents" className="eyebrow hover:text-foreground">Incidents</Link>
        <span className="eyebrow">/</span>
        <span className="eyebrow text-foreground">{inc.key}</span>
        <SeverityBadge severity={inc.severity} />
        <IncidentStatusBadge status={inc.status} />
        {inc.postmortemRequired && <Badge tone={inc.postmortem?.status === PostmortemStatus.PUBLISHED ? "success" : "outline"}><FileText />Postmortem required</Badge>}
      </div>
      {editing ? (
        <TitleForm title={inc.title} onSave={(title) => { patch({ title }); setEditing(false); }} onCancel={() => setEditing(false)} />
      ) : (
        <h1 className="group flex items-start gap-2 text-[22px] font-light leading-snug tracking-tight">
          {inc.title}
          {canWrite && <button onClick={() => setEditing(true)} className="mt-1.5 rounded-full p-1 text-muted-foreground opacity-0 hover:bg-accent group-hover:opacity-100 focus:opacity-100" aria-label="Edit title"><Pencil className="size-4" /></button>}
        </h1>
      )}
      {canWrite && (
        <div className="mt-4 flex flex-wrap items-center gap-2">
          <EnumSelect type={IncidentStatus} options={STATUSES.map((s) => [s, enumLabel(IncidentStatus, s)])} value={inc.status} onChange={(status) => patch({ status })} className="w-48" aria-label="Status" />
          <EnumSelect type={Severity} options={SEVERITIES.map((s) => [s, Severity[s]])} value={inc.severity} onChange={(severity) => patch({ severity })} className="w-28" aria-label="Severity" />
          <MultiSelect label="Teams" value={inc.teamIds} onChange={(v) => v.length && patch({ teamIds: v })} options={teams.map((t) => ({ value: t.id, label: t.name }))} />
        </div>
      )}
    </div>
  );
}

function TitleForm({ title, onSave, onCancel }: { title: string; onSave: (title: string) => void; onCancel: () => void }) {
  const [text, setText] = useState(title);
  return (
    <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); onSave(text); }}>
      <Input value={text} onChange={(e) => setText(e.target.value)} className="h-11 text-[18px]" autoFocus />
      <Button type="submit">Save</Button>
      <Button type="button" variant="ghost" onClick={onCancel}>Cancel</Button>
    </form>
  );
}
