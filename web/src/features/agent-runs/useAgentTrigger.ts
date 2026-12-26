import { useState } from "react";
import { Code, ConnectError } from "@connectrpc/connect";
import type { AgentAction, AgentConfig } from "@/gen/mayday/v1/agents_pb";
import { items, rpc } from "@/lib/api";
import { actionLabel } from "@/lib/enums";
import { useToast } from "@/lib/toast";
import type { Subject } from "./subject";

/** Starts an agent on behalf of the signed-in person; the agent gets that person's permissions. */
export function useAgentTrigger(subject: Subject, onStarted?: () => void) {
  const toast = useToast();
  const [pending, setPending] = useState<AgentAction | null>(null);
  const [agents, setAgents] = useState<AgentConfig[]>([]);
  const [agentId, setAgentId] = useState("");
  const [prompt, setPrompt] = useState("");
  const [busy, setBusy] = useState(false);
  const [refusal, setRefusal] = useState<{ text: string; warning: boolean } | null>(null);

  const open = async (action: AgentAction) => {
    setPending(action);
    setPrompt("");
    setRefusal(null);
    try {
      const list = await items(rpc.agents.listEligibleAgents({ action }));
      setAgents(list);
      setAgentId(list[0]?.id ?? "");
    } catch (e) {
      toast.error(e);
    }
  };

  const start = async () => {
    if (!pending) return;
    setBusy(true);
    setRefusal(null);
    try {
      await rpc.agentRuns.startRun({ subjectKind: subject.kind, subjectRef: subject.ref, action: pending, agentId: agentId || undefined, prompt });
      toast.show(`${actionLabel(pending)} started. Progress appears on the timeline.`, "success");
      setPending(null);
      onStarted?.();
    } catch (e) {
      const { code, rawMessage } = ConnectError.from(e);
      if (code === Code.Unauthenticated) toast.error(e);
      else setRefusal({ text: rawMessage, warning: code === Code.Unavailable || code === Code.ResourceExhausted });
    } finally {
      setBusy(false);
    }
  };

  return { agents, agentId, setAgentId, prompt, setPrompt, busy, refusal, action: pending, open, close: () => setPending(null), start };
}
