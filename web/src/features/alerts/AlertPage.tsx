import { useParams } from "react-router";
import { Code } from "@connectrpc/connect";
import { AgentAction, SubjectKind } from "@/gen/mayday/v1/agents_pb";
import { Card, CardHeader, Empty, Spinner } from "@/components/ui";
import { LoadFailed } from "@/components/LoadFailed";
import { AgentActions } from "@/features/agent-runs/AgentActions";
import { AgentRuns } from "@/features/agent-runs/AgentRuns";
import { AlertEscalation } from "@/features/escalation/AlertEscalation";
import { useAlert } from "@/features/alerts/useAlert";
import { AlertHeader } from "@/features/alerts/AlertHeader";
import { AlertHistory } from "@/features/alerts/AlertHistory";
import { AlertIncident } from "@/features/alerts/AlertIncident";
import { AlertDetails } from "@/features/alerts/AlertDetails";

/** Another alert is a new page: no action, draft or data of the previous alert stays. */
export function AlertPage() {
  const { id = "" } = useParams();
  return <OneAlert key={id} id={id} />;
}

function OneAlert({ id }: { id: string }) {
  const { alert: a, error, reload, incident, history, actions } = useAlert(id);
  if (error && !a) return error.code === Code.NotFound ? <Empty title="Alert not found">{error.rawMessage}</Empty> : <LoadFailed what="alert" error={error} onRetry={reload} />;
  if (!a) return <div className="flex justify-center p-16"><Spinner /></div>;
  const subject = { kind: SubjectKind.ALERT, ref: a.id };
  return (
    <>
      <AlertHeader alert={a} actions={actions} />
      <div className="grid gap-5 lg:grid-cols-[minmax(0,1fr)_340px]">
        <div className="space-y-5">
          <AlertHistory alert={a} entries={history} onNote={actions.addNote} />
          <Card>
            <CardHeader title="Agent runs" />
            <AgentRuns subject={subject} subjectId={a.id} />
          </Card>
        </div>
        <div className="space-y-5">
          <AlertEscalation alert={a} />
          <AgentActions subject={subject} actions={[AgentAction.ANALYZE, AgentAction.REMEDIATE]} />
          <AlertIncident incident={incident} onLink={actions.link} />
          <AlertDetails alert={a} />
        </div>
      </div>
    </>
  );
}
