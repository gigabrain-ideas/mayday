import { useState } from "react";
import { BellPlus, ScrollText } from "lucide-react";
import { AgentAction, SubjectKind } from "@/gen/mayday/v1/agents_pb";
import type { Incident } from "@/gen/mayday/v1/incidents_pb";
import { useSession } from "@/lib/session";
import { Button, Textarea } from "@/components/ui";
import { DictateButton } from "@/components/DictateButton";
import { AgentTriggerDialog } from "@/features/agent-runs/AgentTriggerDialog";
import { useAgentTrigger } from "@/features/agent-runs/useAgentTrigger";

export function Resolution({ inc, onSave, onAgent }: { inc: Incident; onSave: (notes: string) => Promise<boolean>; onAgent: () => void }) {
  const { canWrite } = useSession();
  // The text of this person until it is saved. Without one, the page shows the saved notes, also when another person changes them.
  const [draft, setDraft] = useState<string>();
  const notes = draft ?? inc.resolutionNotes;
  const dirty = notes !== inc.resolutionNotes;
  const trigger = useAgentTrigger({ kind: SubjectKind.INCIDENT, ref: inc.key }, onAgent);
  const save = async () => {
    if (await onSave(notes)) setDraft((d) => (d === notes ? undefined : d));
  };
  return (
    <div className="space-y-3 p-5">
      <p className="text-muted-foreground">Explain how the issue was solved: the commands, the checks, the decisions. An agent can draft a team runbook from this text. A team admin approves the draft on the Runbooks page.</p>
      <div className="flex gap-2">
        <Textarea value={notes} onChange={(e) => setDraft(e.target.value)} disabled={!canWrite} className="min-h-56" placeholder="We rolled back the deploy. Then we..." />
        {canWrite && <DictateButton onText={(t) => setDraft((p = inc.resolutionNotes) => (p ? p + " " : "") + t)} />}
      </div>
      {canWrite && (
        <div className="flex flex-wrap justify-end gap-2">
          <Button variant="outline" onClick={() => trigger.open(AgentAction.RUNBOOK)} disabled={!inc.resolutionNotes.trim() || dirty}><ScrollText /> Draft runbook</Button>
          <Button variant="outline" onClick={() => trigger.open(AgentAction.ALERT_RULE)} disabled={!inc.resolutionNotes.trim() || dirty}><BellPlus /> Propose alert rule</Button>
          <Button onClick={save} disabled={!dirty}>Save</Button>
        </div>
      )}
      <AgentTriggerDialog trigger={trigger} />
    </div>
  );
}
