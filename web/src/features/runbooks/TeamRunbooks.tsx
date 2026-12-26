import { useState } from "react";
import { useSearchParams } from "react-router";
import { BadgeCheck, Ban, ChevronDown, ChevronRight, Pencil, Plus, ScrollText } from "lucide-react";
import type { Team } from "@/gen/mayday/v1/directory_pb";
import { RunbookStatus, type AgentRunbook } from "@/gen/mayday/v1/runbooks_pb";
import { rpc } from "@/lib/api";
import { useLiveQuery } from "@/lib/hooks";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { dateTime } from "@/lib/utils";
import { Markdown } from "@/lib/markdown";
import { Badge, Button, Card, CardHeader, Dialog, Empty, Spinner } from "@/components/ui";
import { STATUS, matchText } from "@/features/runbooks/runbook";
import { RunbookForm } from "@/features/runbooks/RunbookForm";
import { AutonomyBlocked } from "@/features/runbooks/AutonomyBlocked";
import { useKeepInView } from "@/features/runbooks/useKeepInView";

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
  const showBlocked = !!autonomy && !autonomy.on && !!runbooks?.some((rb) => rb.status === RunbookStatus.APPROVED || team.canManageMembers);
  const [params] = useSearchParams();
  const [linked] = useState(() => params.get("runbook"));
  const [open, setOpen] = useState<string | null>(linked);
  useKeepInView(linked && `runbook-${linked}`, !!list.data);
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
