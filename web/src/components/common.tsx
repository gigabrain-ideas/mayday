import { Bot, CircleAlert, CircleCheck, CircleDot, Cog, Copy, ExternalLink, Mic, MicOff, TriangleAlert, User as UserIcon } from "lucide-react";
import { useId, useState } from "react";
import { RunStatus } from "@/gen/mayday/v1/agents_pb";
import { AlertStatus } from "@/gen/mayday/v1/alerting_pb";
import { ActorKind, Severity, type Actor } from "@/gen/mayday/v1/common_pb";
import type { User } from "@/gen/mayday/v1/identity_pb";
import { IncidentStatus } from "@/gen/mayday/v1/incidents_pb";
import { errorText } from "@/lib/api";
import { enumLabel } from "@/lib/enums";
import { Badge, Button, Input, Tip } from "@/components/ui";
import { usePeopleSearch, usePerson, useUserName } from "@/lib/people";
import { useDictation } from "@/lib/dictation";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";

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

export function ActorIcon({ actor, className = "size-4" }: { actor?: Actor; className?: string }) {
  if (actor?.kind === ActorKind.AGENT) return <Bot className={className} strokeWidth={2} />;
  if (actor?.kind === ActorKind.SYSTEM) return <Cog className={className} strokeWidth={2} />;
  return <UserIcon className={className} strokeWidth={2} />;
}

export function ActorName({ actor }: { actor?: Actor }) {
  const userName = useUserName([actor?.onBehalfOf]);
  return (
    <span>
      {actor?.name}
      {actor?.onBehalfOf && <span className="text-muted-foreground"> for {userName(actor.onBehalfOf)}</span>}
    </span>
  );
}

/** Voice input. Stylus input (for example Apple Pencil Scribble) works in every text field without extra code. */
export function DictateButton({ onText }: { onText: (t: string) => void }) {
  const d = useDictation(onText);
  if (!d.supported) return null;
  return (
    <Tip content={d.listening ? "Stop dictation" : "Dictate with your voice"}>
      <Button type="button" variant={d.listening ? "destructive" : "ghost"} size="icon" onClick={d.toggle} aria-label="Dictate">
        {d.listening ? <MicOff /> : <Mic />}
      </Button>
    </Tip>
  );
}

/** A load that failed. Never show an empty list in its place: the data is unknown, not empty. */
export function LoadFailed({ what, error, onRetry }: { what: string; error?: Error; onRetry: () => void }) {
  return (
    <div className="flex flex-col items-center gap-2 px-6 py-10 text-center" role="alert">
      <CircleAlert className="size-6 text-destructive" />
      <div className="font-medium">Mayday could not load the {what}</div>
      <p className="max-w-md text-[12px] text-muted-foreground">{(error && errorText(error)) || "The server did not answer."} Mayday tries again when the connection is back.</p>
      <Button size="sm" variant="outline" onClick={onRetry}>Try again</Button>
    </div>
  );
}

export function PageHeader({ title, eyebrow, actions, children }: { title: React.ReactNode; eyebrow?: React.ReactNode; actions?: React.ReactNode; children?: React.ReactNode }) {
  return (
    <div className="mb-5 flex flex-wrap items-end justify-between gap-3">
      <div className="min-w-0">
        {eyebrow && <div className="eyebrow mb-1">{eyebrow}</div>}
        <h1 className="text-[20px] font-light leading-tight tracking-tight">{title}</h1>
        {children}
      </div>
      {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
    </div>
  );
}

/** Link to the trace of a run in the tracing UI, or undefined when tracing or the link template is not configured. */
function traceUrl(template: string, traceId: string): string | undefined {
  return template ? template.split("{traceId}").join(encodeURIComponent(traceId)) : undefined;
}

/** Link to the OpenTelemetry trace of an agent run. Without MAYDAY_TRACE_URL_TEMPLATE the trace ID is shown for copying. */
export function RunTrace({ traceId }: { traceId?: string }) {
  const { me } = useSession();
  const toast = useToast();
  if (!traceId) return null;
  const url = traceUrl(me.traceUrlTemplate, traceId);
  if (url) {
    return (
      <a href={url} target="_blank" rel="noreferrer" className="inline-flex items-center gap-1 text-[12px] hover:underline">
        <ExternalLink className="size-3.5" /> View trace
      </a>
    );
  }
  return (
    <Tip content="Copy the trace ID">
      <button type="button" onClick={() => navigator.clipboard?.writeText(traceId).then(() => toast.show("Trace ID copied."))}
        className="inline-flex items-center gap-1 font-mono text-[12px] text-muted-foreground hover:text-foreground">
        <Copy className="size-3.5" /> {traceId}
      </button>
    </Tip>
  );
}

/** Typeahead for one person: suggestions appear under the field after 2 characters. */
export function PersonSelect({ label, placeholder, value = "", onPick, exclude, disabled }: {
  label: string; placeholder: string; value?: string; onPick: (id: string) => void; exclude?: (u: User) => boolean; disabled?: boolean;
}) {
  const [q, setQ] = useState("");
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const listId = useId();
  const found = usePeopleSearch(q).filter((u) => !exclude?.(u));
  const picked = usePerson(value);
  const shown = open && q.trim().length >= 2;
  const pick = (u: User) => { onPick(u.id); setQ(""); setOpen(false); };
  const close = () => { setQ(""); setOpen(false); };
  const onKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      setOpen(true);
      if (found.length) setActive((a) => (a + (e.key === "ArrowDown" ? 1 : found.length - 1)) % found.length);
    } else if (e.key === "Enter" && shown && found[active]) {
      e.preventDefault();
      pick(found[active]);
    } else if (e.key === "Escape" && open) {
      e.preventDefault();
      close();
    }
  };
  return (
    <div className="relative">
      <Input role="combobox" aria-label={label} aria-autocomplete="list" aria-expanded={shown} aria-controls={listId}
        aria-activedescendant={shown && found[active] ? `${listId}-${active}` : undefined} autoComplete="off" disabled={disabled}
        value={open ? q : picked ? `${picked.name} · ${picked.email}` : ""} placeholder={open ? "Type a name or email" : placeholder}
        onFocus={() => setOpen(true)} onBlur={close} onKeyDown={onKeyDown}
        onChange={(e) => { setQ(e.target.value); setActive(0); setOpen(true); }} />
      {shown && (
        <ul id={listId} role="listbox" aria-label={label}
          className="absolute z-50 mt-1 max-h-72 w-full overflow-y-auto rounded-md border bg-card/95 p-1 shadow-lg backdrop-blur animate-in">
          {found.map((u, i) => (
            <li key={u.id} id={`${listId}-${i}`} role="option" aria-selected={i === active}
              className={`cursor-pointer rounded px-2 py-1.5 text-[13px] ${i === active ? "bg-accent" : ""}`}
              onMouseEnter={() => setActive(i)} onMouseDown={(e) => { e.preventDefault(); pick(u); }}>
              {u.name} <span className="text-muted-foreground">· {u.email}</span>
            </li>
          ))}
          {found.length === 0 && <li className="px-2 py-1.5 text-[13px] text-muted-foreground">No matches</li>}
        </ul>
      )}
    </div>
  );
}
