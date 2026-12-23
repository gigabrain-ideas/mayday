import { Link } from "react-router";
import { RunTrigger, SubjectKind } from "@/gen/mayday/v1/agents_pb";
import { items, rpc } from "@/lib/api";
import { actionLabel } from "@/lib/enums";
import { useLiveQuery } from "@/lib/hooks";
import { ago } from "@/lib/utils";
import { Card, CardHeader, Empty, Table, Td, Th } from "@/components/ui";
import { RunStatusBadge } from "@/components/badges";
import { RunTrace } from "@/components/RunTrace";

/** The last runs of all agents. */
export function RecentRuns() {
  const runs = useLiveQuery(() => items(rpc.agentRuns.listRuns({ limit: 25 })), [], ["agent_run.updated"]);
  return (
    <Card>
      <CardHeader title="Recent runs" />
      {!runs.data?.length ? <Empty title="No runs yet" /> : (
        <Table>
          <thead><tr><Th>Agent</Th><Th>Action</Th><Th>Subject</Th><Th>Status</Th><Th>Trigger</Th><Th>Started</Th><Th>Trace</Th></tr></thead>
          <tbody>
            {runs.data.map((r) => (
              <tr key={r.id}>
                <Td>{r.agentName}</Td><Td>{actionLabel(r.action)}</Td>
                <Td><Link className="hover:underline" to={r.subjectKind === SubjectKind.INCIDENT ? `/incidents/${r.subjectLabel}` : `/alerts/${r.subjectId}`}>{r.subjectLabel}</Link></Td>
                <Td><RunStatusBadge status={r.status} /></Td><Td className="text-muted-foreground">{RunTrigger[r.trigger].toLowerCase()}</Td><Td className="text-muted-foreground">{ago(r.createdAt)}</Td><Td><RunTrace traceId={r.traceId} /></Td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}
    </Card>
  );
}
