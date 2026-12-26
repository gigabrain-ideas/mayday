import { BellPlus, Bot, FileText, GitPullRequest, ListChecks, ScrollText, Search, Wrench } from "lucide-react";
import { AgentAction } from "@/gen/mayday/v1/agents_pb";
import { actionLabel } from "@/lib/enums";
import { useSession } from "@/lib/session";
import { Button, Card, CardHeader } from "@/components/ui";
import type { Subject } from "@/features/agent-runs/subject";
import { AgentTriggerDialog } from "@/features/agent-runs/AgentTriggerDialog";
import { useAgentTrigger } from "@/features/agent-runs/useAgentTrigger";

export const ACTION_ICON: Record<AgentAction, typeof Bot> = {
  [AgentAction.UNSPECIFIED]: Bot, [AgentAction.ANALYZE]: Search, [AgentAction.REMEDIATE]: Wrench, [AgentAction.PATCH]: GitPullRequest,
  [AgentAction.TIMELINE]: ListChecks, [AgentAction.POSTMORTEM]: FileText, [AgentAction.RUNBOOK]: ScrollText, [AgentAction.ALERT_RULE]: BellPlus,
};

export function AgentActions({ subject, actions }: { subject: Subject; actions: AgentAction[] }) {
  const { canWrite } = useSession();
  const trigger = useAgentTrigger(subject);
  if (!canWrite) return null;
  return (
    <Card>
      <CardHeader title="Agents" />
      <div className="grid grid-cols-2 gap-2 p-3">
        {actions.map((a) => {
          const Icon = ACTION_ICON[a];
          return (
            <Button key={a} variant="outline" size="sm" className="min-w-0 justify-start px-3 tracking-wide" onClick={() => trigger.open(a)} title={actionLabel(a)}>
              <Icon /> <span className="truncate">{actionLabel(a)}</span>
            </Button>
          );
        })}
      </div>
      <AgentTriggerDialog trigger={trigger} />
    </Card>
  );
}
