import { Bot } from "lucide-react";
import { RunStatus, RunTrigger } from "@/gen/mayday/v1/agents_pb";
import { items, rpc } from "@/lib/api";
import { actionLabel } from "@/lib/enums";
import { useLive, useQuery } from "@/lib/hooks";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { ago } from "@/lib/utils";
import { Button, Empty, Spinner } from "@/components/ui";
import { RunStatusBadge } from "@/components/badges";
import { RunTrace } from "@/components/RunTrace";
import { Markdown } from "@/lib/markdown";
import type { Subject } from "@/features/agent-runs/subject";
import { ACTION_ICON } from "@/features/agent-runs/AgentActions";
import { PatchDecision } from "@/features/agent-runs/PatchDecision";

export function AgentRuns({ subject, subjectId }: { subject: Subject; subjectId: string }) {
  const { data, reload } = useQuery(() => items(rpc.agentRuns.listRuns({ subjectKind: subject.kind, subjectRef: subject.ref })), [subject.kind, subject.ref]);
  const { canWrite } = useSession();
  const userName = useUserName((data ?? []).map((r) => r.onBehalfOf));
  const toast = useToast();
  useLive({ subject: subjectId }, (t, _id, d) => t === "agent_run.updated" && d.subjectId === subjectId, reload);
  if (!data) return <div className="flex justify-center p-8"><Spinner /></div>;
  if (data.length === 0) return <Empty icon={<Bot />} title="No agent runs yet">Use the agent buttons to start an analysis, a patch or a postmortem draft.</Empty>;
  return (
    <div className="divide-y">
      {data.map((r) => {
        const Icon = ACTION_ICON[r.action];
        return (
          <details key={r.id} className="group px-4 py-3">
            <summary className="flex cursor-pointer list-none flex-wrap items-center gap-3">
              <Icon className="size-4" />
              <span className="font-medium">{actionLabel(r.action)}</span>
              <span className="text-muted-foreground">by {r.agentName}</span>
              <RunStatusBadge status={r.status} />
              <span className="ml-auto text-[12px] text-muted-foreground">
                {r.trigger === RunTrigger.AUTO ? "automatic" : `for ${userName(r.onBehalfOf)}`} · {ago(r.createdAt)}
              </span>
            </summary>
            <div className="mt-3 space-y-2 pl-7">
              {r.prompt && <p className="text-muted-foreground">Instructions: {r.prompt}</p>}
              {r.output && <Markdown text={r.output} />}
              {r.error && <p className="text-destructive">{r.error}</p>}
              <RunTrace traceId={r.traceId} />
              {r.approvedBy && <p className="text-muted-foreground">Approved by {r.approvedBy.name}{r.approvedAt && ` · ${ago(r.approvedAt)}`}</p>}
              {canWrite && r.status === RunStatus.AWAITING_APPROVAL && <PatchDecision run={r} onDone={reload} />}
              {canWrite && !r.finished && (
                <Button size="sm" variant="ghost" onClick={() => rpc.agentRuns.cancelRun({ id: r.id }).then(reload).catch(toast.error)}>Cancel run</Button>
              )}
            </div>
          </details>
        );
      })}
    </div>
  );
}
