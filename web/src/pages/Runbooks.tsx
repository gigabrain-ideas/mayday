import { useEffect, useState } from "react";
import { Link, Navigate, useParams, useSearchParams } from "react-router";
import { BadgeCheck, Ban, ChevronDown, ChevronRight, Pencil, Plus, ScrollText, TriangleAlert } from "lucide-react";
import { items, rpc, type AgentRunbook, type EffectiveSetting, type RunbookStatus, type SettingsView, type Team } from "@/lib/api";
import { RELOAD_SPREAD, useLive, useQuery } from "@/lib/hooks";
import { useSession, useTeamOwner } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { dateTime } from "@/lib/utils";
import { Markdown } from "@/lib/markdown";
import { Badge, Button, Card, CardHeader, Dialog, DialogContent, Empty, Field, Input, Spinner, Textarea } from "@/components/ui";

const STATUS: Record<RunbookStatus, { label: string; tone: "outline" | "success" | "neutral" }> = {
  DRAFT: { label: "Draft", tone: "outline" }, APPROVED: { label: "Approved for agents", tone: "success" }, REVOKED: { label: "Revoked", tone: "neutral" },
};

const matchText = (rb: AgentRunbook) => [
  rb.match.source && `source ${rb.match.source}`,
  ...Object.entries(rb.match.labels).map(([k, v]) => `${k}=${v}`),
  rb.match.fingerprint && `fingerprint ${rb.match.fingerprint}`,
].filter(Boolean).join(" · ");

/** Runbooks that teams approve for agentic use on one type of alert. See docs/domain.md. */
export function TeamRunbooks({ team }: { team: Team }) {
  const owner = useTeamOwner();
  const isOwner = owner(team);
  const { canWrite, userName, me, teams } = useSession();
  const teamOf = (id?: string) => teams.find((t) => t.id === id);
  const proposing = (rb: AgentRunbook) => rb.proposedByTeam ?? rb.teamIds[0];
  const canApprove = (rb: AgentRunbook) => canWrite && rb.status !== "APPROVED" &&
    ((!rb.proposerApproval && owner(teamOf(proposing(rb)))) ||
      (!!rb.amendedByTeam && !rb.amenderApproval && (!!me.user.teams[rb.amendedByTeam] || owner(teamOf(rb.amendedByTeam)))));
  const toast = useToast();
  const list = useQuery(() => items(rpc.runbooks.listRunbooks<{ items: AgentRunbook[] }>({ teamId: team.id })), [team.id]);
  useLive({ types: ["runbook.*"] }, (t) => t.startsWith("runbook."), list.reload, RELOAD_SPREAD);
  const [editing, setEditing] = useState<AgentRunbook | "new" | null>(null);
  const settings = useQuery(() => rpc.policy.getSettings<SettingsView>({ scope: "TEAM", scopeId: team.id }), [team.id]);
  useLive({ types: ["setting.changed"] }, (t) => t === "setting.changed", settings.reload, RELOAD_SPREAD);
  const autonomy = settings.data?.effective.find((s) => s.key === AUTO_REMEDIATION);
  const showBlocked = !!autonomy && autonomy.value !== "true" && !!list.data?.some((rb) => rb.status === "APPROVED" || isOwner);
  const [params] = useSearchParams();
  const [linked] = useState(() => params.get("runbook"));
  const [open, setOpen] = useState<string | null>(linked);
  useEffect(() => {
    const el = list.data && linked ? document.getElementById(`runbook-${linked}`) : null;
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
  }, [!!list.data, linked]);
  const act = async (call: Promise<unknown>) => {
    try { await call; list.reload(); } catch (e) { toast.error(e); }
  };
  return (
    <Card>
      <CardHeader title="Runbooks for agents" action={canWrite && <Button size="sm" variant="outline" onClick={() => setEditing("new")}><Plus /> New runbook</Button>} />
      {showBlocked && autonomy && <AutonomyBlocked setting={autonomy} />}
      {!list.data ? <div className="flex justify-center p-6"><Spinner /></div> : list.data.length === 0 ? (
        <Empty icon={<ScrollText />} title="No runbooks">
          Write the procedure for a type of alert. When the teams approve it, an agent follows it and closes these alerts alone.
        </Empty>
      ) : (
        <div className="divide-y">
          {list.data.map((rb) => (
            <div key={rb.id} id={`runbook-${rb.id}`} className="space-y-2 px-4 py-3">
              <div className="flex flex-wrap items-center gap-2">
                <button className="flex items-center gap-1 font-medium" aria-expanded={open === rb.id} onClick={() => setOpen(open === rb.id ? null : rb.id)}>
                  {open === rb.id ? <ChevronDown className="size-4" /> : <ChevronRight className="size-4" />}{rb.title}
                </button>
                <Badge tone={STATUS[rb.status].tone}>{STATUS[rb.status].label}</Badge>
                <span className="flex-1" />
                {canApprove(rb) && <Button size="sm" onClick={() => act(rpc.runbooks.approveRunbook({ id: rb.id, version: rb.version }))}><BadgeCheck /> Approve</Button>}
                {isOwner && rb.status === "APPROVED" && <Button size="sm" variant="ghost" onClick={() => act(rpc.runbooks.revokeRunbook({ id: rb.id }))}><Ban /> Revoke</Button>}
                {canWrite && (rb.status !== "APPROVED" || isOwner) && <Button size="sm" variant="ghost" onClick={() => setEditing(rb)}><Pencil /> Edit</Button>}
              </div>
              <div className="text-[12px] text-muted-foreground">Alerts with {matchText(rb)}</div>
              <div className="flex flex-wrap gap-1">{rb.allowedTools.map((t) => <Badge key={t} tone="outline">{t}</Badge>)}</div>
              {rb.status !== "APPROVED" && (
                <div className="text-[11.5px] text-muted-foreground">
                  {rb.proposerApproval ? `Approved for ${teamOf(proposing(rb))?.name ?? "the proposing team"} by ${userName(rb.proposerApproval.userId)}` : `Waiting for an admin of ${teamOf(proposing(rb))?.name ?? "the proposing team"}`}
                  {rb.amendedByTeam && (rb.amenderApproval ? ` · approved for ${teamOf(rb.amendedByTeam)?.name ?? "the amending team"} by ${userName(rb.amenderApproval.userId)}` : ` · waiting for a member of ${teamOf(rb.amendedByTeam)?.name ?? "the team that last amended it"}`)}
                </div>
              )}
              {rb.status === "APPROVED" && rb.approvedBy && (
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
    source: runbook?.match.source ?? "",
    labels: Object.entries(runbook?.match.labels ?? {}).map(([k, v]) => `${k}=${v}`).join(", "),
    fingerprint: runbook?.match.fingerprint ?? "",
    tools: (runbook?.allowedTools ?? ["resolve_alert"]).join(", "),
  }));
  const save = async () => {
    const labels = Object.fromEntries(f.labels.split(",").map((s) => s.trim()).filter(Boolean).map((s) => [s.split("=")[0].trim(), s.slice(s.indexOf("=") + 1).trim()]));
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
function AutonomyBlocked({ setting }: { setting: EffectiveSetting }) {
  const locked = setting.enforcement === "LOCKED" && (setting.enforcedBy === "ORG" || setting.enforcedBy === "PROJECT");
  const who = setting.enforcedBy === "PROJECT" ? "Project administrators" : "Organization administrators";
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
  const { teams } = useSession();
  const runbook = useQuery(() => rpc.runbooks.getRunbook<AgentRunbook>({ id }), [id]);
  if (runbook.error) return <Navigate to="/oncall" replace />;
  if (!runbook.data) return <div className="flex justify-center p-8"><Spinner /></div>;
  const team = teams.find((t) => t.id === runbook.data!.teamIds[0]);
  return <Navigate to={`/oncall?team=${encodeURIComponent(team?.slug ?? runbook.data.teamIds[0])}&runbook=${encodeURIComponent(id)}`} replace />;
}
