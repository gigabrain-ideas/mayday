import { Link } from "react-router";
import { Bot } from "lucide-react";
import { AgentKind } from "@/gen/mayday/v1/agents_pb";
import { actionLabel } from "@/lib/enums";
import { Button, Dialog, DialogContent, Empty, Field, NativeSelect, Spinner, Textarea } from "@/components/ui";
import { DictateButton } from "@/components/DictateButton";
import type { useAgentTrigger } from "./useAgentTrigger";

/** Asks which agent starts the action of the trigger, and with which instructions. */
export function AgentTriggerDialog({ trigger }: { trigger: ReturnType<typeof useAgentTrigger> }) {
  const { action, agents, agentId, setAgentId, prompt, setPrompt, busy, refusal, close, start } = trigger;
  return (
    <Dialog open={action !== null} onOpenChange={(o) => !o && close()}>
      {action && (
        <DialogContent title={actionLabel(action)} description="The agent acts on your behalf and has your permissions. Every change it makes is recorded with its name and yours.">
          {agents.length === 0 ? (
            <Empty icon={<Bot />} title="No agent can do this yet">
              Configure the LLM provider for the built-in agent, or add an external agent with this action in <Link className="underline" to="/settings/agents">Settings → Agents</Link>.
            </Empty>
          ) : (
            <div className="space-y-4">
              <Field label="Agent">
                <NativeSelect value={agentId} onChange={(e) => setAgentId(e.target.value)}>
                  {agents.map((a) => <option key={a.id} value={a.id}>{a.name}{a.kind === AgentKind.INTERNAL ? " (built-in)" : ""}</option>)}
                </NativeSelect>
              </Field>
              <Field label="Instructions (optional)" hint="For example: focus on the database, or open the pull request in repository X.">
                <div className="flex gap-2">
                  <Textarea value={prompt} onChange={(e) => setPrompt(e.target.value)} className="min-h-20" />
                  <DictateButton onText={(t) => setPrompt((p) => (p ? p + " " : "") + t)} />
                </div>
              </Field>
              {refusal && (
                <p role="alert" className={refusal.warning ? "rounded-lg border border-warning/50 bg-warning-soft p-3" : "rounded-lg border border-destructive/40 bg-destructive-soft p-3 text-destructive"}>
                  {refusal.text}
                </p>
              )}
              <div className="flex justify-end gap-2">
                <Button variant="ghost" onClick={() => close()}>Cancel</Button>
                <Button onClick={start} disabled={busy}>{busy ? <Spinner /> : <Bot />} Start</Button>
              </div>
            </div>
          )}
        </DialogContent>
      )}
    </Dialog>
  );
}
