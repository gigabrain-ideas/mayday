import { useState } from "react";
import type { Team } from "@/gen/mayday/v1/directory_pb";
import type { AgentRunbook } from "@/gen/mayday/v1/runbooks_pb";
import { rpc } from "@/lib/api";
import { useToast } from "@/lib/toast";
import { Button, DialogContent, Field, Input, Textarea } from "@/components/ui";

export function RunbookForm({ team, runbook, onDone }: { team: Team; runbook?: AgentRunbook; onDone: () => void }) {
  const toast = useToast();
  const [f, setF] = useState(() => ({
    title: runbook?.title ?? "",
    body: runbook?.body ?? "",
    source: runbook?.match?.source ?? "",
    labels: Object.entries(runbook?.match?.labels ?? {}).map(([k, v]) => `${k}=${v}`).join(", "),
    fingerprint: runbook?.match?.fingerprint ?? "",
    tools: (runbook?.allowedTools ?? ["resolve_alert"]).join(", "),
  }));
  const save = async () => {
    const pairs = f.labels.split(",").map((s) => s.trim()).filter(Boolean);
    const incomplete = pairs.find((s) => !s.includes("="));
    if (incomplete) { toast.error(new Error(`Write the label “${incomplete}” as name=value.`)); return; }
    const labels = Object.fromEntries(pairs.map((s) => [s.split("=")[0].trim(), s.slice(s.indexOf("=") + 1).trim()]));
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
