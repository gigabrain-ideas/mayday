import { useState } from "react";
import type { AgentRun } from "@/gen/mayday/v1/agents_pb";
import { rpc } from "@/lib/api";
import { useToast } from "@/lib/toast";
import { Button, Field, Textarea } from "@/components/ui";

/** Policy agents.patch_requires_approval: the patch is not done until a person approves it. */
export function PatchDecision({ run, onDone }: { run: AgentRun; onDone: () => void }) {
  const toast = useToast();
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const act = (call: Promise<unknown>) => {
    setBusy(true);
    call.then(onDone).catch(toast.error).finally(() => setBusy(false));
  };
  return (
    <div className="space-y-2 rounded-md border p-3">
      <p>Review the patch of {run.agentName}. Nobody may apply it before you approve it.</p>
      {rejecting ? (
        <>
          <Field label="Reason for the rejection">
            <Textarea value={reason} onChange={(e) => setReason(e.target.value)} rows={2} autoFocus />
          </Field>
          <div className="flex gap-2">
            <Button size="sm" variant="destructive" disabled={busy || !reason.trim()} onClick={() => act(rpc.agentRuns.rejectRun({ id: run.id, reason }))}>Reject patch</Button>
            <Button size="sm" variant="ghost" disabled={busy} onClick={() => setRejecting(false)}>Back</Button>
          </div>
        </>
      ) : (
        <div className="flex gap-2">
          <Button size="sm" disabled={busy} onClick={() => act(rpc.agentRuns.approveRun({ id: run.id }))}>Approve patch</Button>
          <Button size="sm" variant="outline" disabled={busy} onClick={() => setRejecting(true)}>Reject</Button>
        </div>
      )}
    </div>
  );
}
