import { useState } from "react";
import { useParams } from "react-router";
import { Code } from "@connectrpc/connect";
import { AgentAction, SubjectKind } from "@/gen/mayday/v1/agents_pb";
import { Card, Empty, Spinner, Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui";
import { LoadFailed } from "@/components/LoadFailed";
import { AgentActions } from "@/features/agent-runs/AgentActions";
import { AgentRuns } from "@/features/agent-runs/AgentRuns";
import { useIncident } from "@/features/incidents/useIncident";
import { IncidentHeader } from "@/features/incidents/IncidentHeader";
import { Timeline } from "@/features/incidents/Timeline";
import { Resolution } from "@/features/incidents/Resolution";
import { PostmortemTab } from "@/features/incidents/PostmortemTab";
import { IncidentDetails } from "@/features/incidents/IncidentDetails";
import { LinkedAlerts } from "@/features/incidents/LinkedAlerts";

/** Another incident is a new page: no action, draft or data of the previous incident stays. */
export function IncidentPage() {
  const { key = "" } = useParams();
  return <OneIncident key={key} incidentRef={key} />;
}

function OneIncident({ incidentRef }: { incidentRef: string }) {
  const { incident: inc, error, reload, timeline, actions } = useIncident(incidentRef);
  const [tab, setTab] = useState("timeline");

  if (error && !inc) return error.code === Code.NotFound ? <Empty title="Incident not found">{error.rawMessage}</Empty> : <LoadFailed what="incident" error={error} onRetry={reload} />;
  if (!inc) return <div className="flex justify-center p-16"><Spinner /></div>;

  const subject = { kind: SubjectKind.INCIDENT, ref: inc.key };
  return (
    <>
      <IncidentHeader inc={inc} patch={actions.patch} />
      <div className="grid gap-5 lg:grid-cols-[minmax(0,1fr)_340px]">
        <Card className="min-w-0">
          <Tabs value={tab} onValueChange={setTab}>
            <TabsList className="px-3 pt-1">
              <TabsTrigger value="timeline">Timeline</TabsTrigger>
              <TabsTrigger value="resolution">Resolution</TabsTrigger>
              <TabsTrigger value="postmortem">Postmortem{inc.postmortemRequired && !inc.postmortem ? " •" : ""}</TabsTrigger>
              <TabsTrigger value="agents">Agent runs</TabsTrigger>
            </TabsList>
            <TabsContent value="timeline"><Timeline inc={inc} entries={timeline} onAdd={actions.addEntry} /></TabsContent>
            <TabsContent value="resolution"><Resolution inc={inc} onSave={actions.saveResolution} onAgent={() => setTab("agents")} /></TabsContent>
            <TabsContent value="postmortem"><PostmortemTab inc={inc} onSave={actions.savePostmortem} /></TabsContent>
            <TabsContent value="agents"><AgentRuns subject={subject} subjectId={inc.id} /></TabsContent>
          </Tabs>
        </Card>
        <div className="space-y-5">
          <AgentActions subject={subject} actions={[AgentAction.ANALYZE, AgentAction.PATCH, AgentAction.REMEDIATE, AgentAction.TIMELINE]} />
          <IncidentDetails inc={inc} patch={actions.patch} />
          <LinkedAlerts inc={inc} />
        </div>
      </div>
    </>
  );
}
