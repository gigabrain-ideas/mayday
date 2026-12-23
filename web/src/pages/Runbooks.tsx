import { useEffect, useState } from "react";
import { Link, Navigate, useParams, useSearchParams } from "react-router";
import { BadgeCheck, Ban, ChevronDown, ChevronRight, Pencil, Plus, ScrollText, TriangleAlert } from "lucide-react";
import type { Team } from "@/gen/mayday/v1/directory_pb";
import { Scope } from "@/gen/mayday/v1/policy_pb";
import { RunbookStatus, type AgentRunbook } from "@/gen/mayday/v1/runbooks_pb";
import { rpc } from "@/lib/api";
import { useLiveQuery, useQuery } from "@/lib/hooks";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { dateTime } from "@/lib/utils";
import { Markdown } from "@/lib/markdown";
import { Badge, Button, Card, CardHeader, Dialog, DialogContent, Empty, Field, Input, Spinner, Textarea } from "@/components/ui";

const STATUS: Record<RunbookStatus, { label: string; tone: "outline" | "success" | "neutral" }> = {
  [RunbookStatus.UNSPECIFIED]: { label: "", tone: "outline" },
  [RunbookStatus.DRAFT]: { label: "Draft", tone: "outline" }, [RunbookStatus.APPROVED]: { label: "Approved for agents", tone: "success" }, [RunbookStatus.REVOKED]: { label: "Revoked", tone: "neutral" },
};

const matchText = (rb: AgentRunbook) => [
  rb.match?.source && `source ${rb.match.source}`,
  ...Object.entries(rb.match?.labels ?? {}).map(([k, v]) => `${k}=${v}`),
  rb.match?.fingerprint && `fingerprint ${rb.match.fingerprint}`,
].filter(Boolean).join(" · ");

/** Runbooks that teams approve for agentic use on one type of alert. See docs/domain.md. */
export function TeamRunbooks({ team }: { team: Team }) {
  const { canWrite, teams } = useSession();
  const teamOf = (id?: string) => teams.find((t) => t.id === id);
  const proposing = (rb: AgentRunbook) => rb.proposedByTeam ?? rb.teamIds[0];
  const toast = useToast();
  const list = useLiveQuery(() => rpc.runbooks.listRunbooks({ teamId: team.id }), [team.id], ["runbook.*", "setting.changed"]);
  const [editing, setEditing] = useState<AgentRunbook | "new" | null>(null);
  const autonomy = list.data?.autonomy;
  const runbooks = list.data?.items;
  const userName = useUserName((runbooks ?? []).flatMap((rb) => [rb.proposerApproval?.userId, rb.amenderApproval?.userId, rb.approvedBy?.id]));
  const loaded = !!list.data;
  const showBlocked = !!autonomy && !autonomy.on && !!runbooks?.some((rb) => rb.status === RunbookStatus.APPROVED || team.canManageMembers);
  const [params] = useSearchParams();
  const [linked] = useState(() => params.get("runbook"));
  const [open, setOpen] = useState<string | null>(linked);
  useEffect(() => {
    const el = loaded && linked ? document.getElementById(`runbook-${linked}`) : null;
    if (!el) return;
    const center = () => el.scrollIntoView({ block: "center" });
    center();
    const layout = new ResizeObserver(center);
    layout.observe(document.body);
    const stop = () => layout.disconnect();
    const timer = setTimeout(stop, 3000);
    const inputs = ["wheel", "touchstart", "keydown"];
    inputs.forEach((e) => addEventListener(e, stop, { once: true }));
    return () => { stop(); clearTimeout(timer); inputs.forEach((e) => removeEventListener(e, stop)); };
  }, [loaded, linked]);
  const act = async (call: Promise<unknown>) => {
    try { await call; list.reload(); } catch (e) { toast.error(e); }
  };
  return (
    <Card>
      <CardHeader title="Runbooks for agents" action={canWrite && <Button size="sm" variant="outline" onClick={() => setEditing("new")}><Plus /> New runbook</Button>} />
      {showBlocked && autonomy && <AutonomyBlocked lockedBy={autonomy.lockedBy} />}
      {!runbooks ? <div className="flex justify-center p-6"><Spinner /></div> : runbooks.length === 0 ? (
        <Empty icon={<ScrollText />} title="No runbooks">
          Write the procedure for a type of alert. When the teams approve it, an agent follows it and closes these alerts alone.
        </Empty>
      ) : (
        <div className="divide-y">
          {runbooks.map((rb) => (
            <div key={rb.id} id={`runbook-${rb.id}`} className="space-y-2 px-4 py-3">
              <div className="flex flex-wrap items-center gap-2">
                <button className="flex items-center gap-1 font-medium" aria-expanded={open === rb.id} onClick={() => setOpen(open === rb.id ? null : rb.id)}>
                  {open === rb.id ? <ChevronDown className="size-4" /> : <ChevronRight className="size-4" />}{rb.title}
                </button>
                <Badge tone={STATUS[rb.status].tone}>{STATUS[rb.status].label}</Badge>
                <span className="flex-1" />
                {rb.canApprove && <Button size="sm" onClick={() => act(rpc.runbooks.approveRunbook({ id: rb.id, version: rb.version }))}><BadgeCheck /> Approve</Button>}
                {rb.canRevoke && <Button size="sm" variant="ghost" onClick={() => act(rpc.runbooks.revokeRunbook({ id: rb.id }))}><Ban /> Revoke</Button>}
                {rb.canEdit && <Button size="sm" variant="ghost" onClick={() => setEditing(rb)}><Pencil /> Edit</Button>}
              </div>
              <div className="text-[12px] text-muted-foreground">Alerts with {matchText(rb)}</div>
              <div className="flex flex-wrap gap-1">{rb.allowedTools.map((t) => <Badge key={t} tone="outline">{t}</Badge>)}</div>
              {rb.status !== RunbookStatus.APPROVED && (
                <div className="text-[11.5px] text-muted-foreground">
                  {rb.proposerApproval ? `Approved for ${teamOf(proposing(rb))?.name ?? "the proposing team"} by ${userName(rb.proposerApproval.userId)}` : `Waiting for an admin of ${teamOf(proposing(rb))?.name ?? "the proposing team"}`}
                  {rb.amendedByTeam && (rb.amenderApproval ? ` · approved for ${teamOf(rb.amendedByTeam)?.name ?? "the amending team"} by ${userName(rb.amenderApproval.userId)}` : ` · waiting for a member of ${teamOf(rb.amendedByTeam)?.name ?? "the team that last amended it"}`)}
                </div>
              )}
              {rb.status === RunbookStatus.APPROVED && rb.approvedBy && (
                <div className="text-[11.5px] text-muted-foreground">Approved by {userName(rb.approvedBy.id)} · {dateTime(rb.approvedAt)}</div>
              )}
              {open === rb.id && <div className="rounded-xl border p-3"><Markdown text={rb.body} /></div>}
            </div>
          ))}
        </div>
      )}
      <Dialog open={!!editing} onOpenChange={(o) => !o && setEditing(null)}>
        {editing && <RunbookForm team={team} runbook={editing === "new" ? undefined : editing} onDone={() => { setEditing(null); list.reload(); }} />}
      </Dialog>
    </Card>
  );
}

function RunbookForm({ team, runbook, onDone }: { team: Team; runbook?: AgentRunbook; onDone: () => void }) {
  const toast = useToast();
  const [f, setF] = useState(() => ({
    title: runbook?.title ?? "",
    body: runbook?.body ?? "",
    source: runbook?.match?.source ?? "",
    labels: Object.entries(runbook?.match?.labels ?? {}).map(([k, v]) => `${k}=${v}`).join(", "),
    fingerprint: runbook?.match?.fingerprint ?? "",
    tools: (runbook?.allowedTools ?? ["resolve_alert"]).join(", "),
  }));
  const save = async () => {
    const pairs = f.labels.split(",").map((s) => s.trim()).filter(Boolean);
    const incomplete = pairs.find((s) => !s.includes("="));
    if (incomplete) { toast.error(new Error(`Write the label “${incomplete}” as name=value.`)); return; }
    const labels = Object.fromEntries(pairs.map((s) => [s.split("=")[0].trim(), s.slice(s.indexOf("=") + 1).trim()]));
    const body = {
      teamIds: [team.id], title: f.title, body: f.body, match: { source: f.source, labels, fingerprint: f.fingerprint },
      allowedTools: f.tools.split(",").map((s) => s.trim()).filter(Boolean),
    };
    try {
      await rpc.runbooks.saveRunbook(runbook ? { ...body, id: runbook.id, version: runbook.version } : body);
      onDone();
    } catch (e) { toast.error(e); }
  };
  return (
    <DialogContent title={runbook ? `Edit ${runbook.title}` : `New runbook for ${team.name}`}
      description="An admin of the proposing team approves the runbook. A change also needs a member of the team that last amended it. Then an agent follows it on these alerts and can close them alone.">
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); save(); }}>
        <Field label="Title"><Input value={f.title} onChange={(e) => setF({ ...f, title: e.target.value })} placeholder="Disk full on a database host" required /></Field>
        <Field label="Procedure" hint="Markdown, ASD-STE100: Symptoms, Checks, Procedure, Verification, Escalation.">
          <Textarea value={f.body} onChange={(e) => setF({ ...f, body: e.target.value })} className="min-h-40" required />
        </Field>
        <Field label="Alert source"><Input value={f.source} onChange={(e) => setF({ ...f, source: e.target.value })} placeholder="prometheus" /></Field>
        <Field label="Alert labels" hint="name=value, separated by commas. All must be equal."><Input value={f.labels} onChange={(e) => setF({ ...f, labels: e.target.value })} placeholder="service=db" /></Field>
        <Field label="Fingerprint pattern" hint="* matches any text."><Input value={f.fingerprint} onChange={(e) => setF({ ...f, fingerprint: e.target.value })} placeholder="disk-*" /></Field>
        <Field label="Allowed tools" hint="Write tools the agent can use, separated by commas. resolve_alert lets it close the alert.">
          <Input value={f.tools} onChange={(e) => setF({ ...f, tools: e.target.value })} />
        </Field>
        <div className="flex justify-end"><Button type="submit">Save draft</Button></div>
      </form>
    </DialogContent>
  );
}

const AUTO_REMEDIATION = "agents.auto_remediation";

/** Approved runbooks act only when the team allows automatic agent remediation. */
function AutonomyBlocked({ lockedBy }: { lockedBy?: Scope }) {
  const locked = !!lockedBy;
  const who = lockedBy === Scope.PROJECT ? "Project administrators" : "Organization administrators";
  return (
    <div role="status" className="mx-4 mb-3 flex gap-3 rounded-lg border border-warning/50 bg-warning-soft p-3 text-[13px]">
      <TriangleAlert className="mt-0.5 size-4 shrink-0" />
      <div className="space-y-2">
        <p className="font-medium">
          {locked
            ? `${who} turned off automatic agent remediation (${AUTO_REMEDIATION}) and locked it. Agents cannot follow the approved runbooks of this team alone.`
            : `Automatic agent remediation (${AUTO_REMEDIATION}) is off for this team. Agents cannot follow the approved runbooks of this team alone.`}
        </p>
        <ul className="list-disc space-y-1 pl-4">
          <li>When an alert fires that a runbook covers, Mayday starts no runbook run. Agents can only analyze the alert.</li>
          <li>When an agent resolves the alert, the alert stays in the escalation and pages until a person acknowledges it.</li>
          <li>When the built-in agent follows a runbook, Mayday refuses its next write step, and the agent raises the alert to a person.</li>
          <li>The approvals stay valid. Agents follow the runbooks again as soon as automatic remediation is on.</li>
        </ul>
        <p className="text-muted-foreground">
          {locked ? "To turn it on, ask an administrator to change it in " : "A team owner can turn it on for this team in "}
          <Link className="underline" to="/settings/policies">Settings · Policies</Link>.
        </p>
      </div>
    </div>
  );
}

/** The stable link of a runbook (for example the runbook_url of an alert rule): opens it in the runbooks of its team. */
export function RunbookLinkPage() {
  const { id = "" } = useParams();
  const runbook = useQuery(() => rpc.runbooks.getRunbook({ id }), [id]);
  if (runbook.error) return <Navigate to="/oncall" replace />;
  if (!runbook.data) return <div className="flex justify-center p-8"><Spinner /></div>;
  return <Navigate to={`/oncall?team=${encodeURIComponent(runbook.data.teamIds[0])}&runbook=${encodeURIComponent(id)}`} replace />;
}
