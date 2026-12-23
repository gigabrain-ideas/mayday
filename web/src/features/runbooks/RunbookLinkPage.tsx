import { Navigate, useParams } from "react-router";
import { rpc } from "@/lib/api";
import { useQuery } from "@/lib/hooks";
import { Spinner } from "@/components/ui";

/** The stable link of a runbook (for example the runbook_url of an alert rule): opens it in the runbooks of its team. */
export function RunbookLinkPage() {
  const { id = "" } = useParams();
  const runbook = useQuery(() => rpc.runbooks.getRunbook({ id }), [id]);
  if (runbook.error) return <Navigate to="/oncall" replace />;
  if (!runbook.data) return <div className="flex justify-center p-8"><Spinner /></div>;
  return <Navigate to={`/oncall?team=${encodeURIComponent(runbook.data.teamIds[0])}&runbook=${encodeURIComponent(id)}`} replace />;
}
