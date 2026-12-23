import { AgentAction } from "@/gen/mayday/v1/agents_pb";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { titleCase } from "./utils";

/** A generated enum: TypeScript maps its names to numbers and back. */
type EnumType<E extends number> = Record<string, string | E>;

export const SEVERITIES = [Severity.SEV1, Severity.SEV2, Severity.SEV3, Severity.SEV4, Severity.SEV5];

export const ACTION_LABEL: Record<Exclude<AgentAction, AgentAction.UNSPECIFIED>, string> = {
  [AgentAction.ANALYZE]: "Analyze",
  [AgentAction.REMEDIATE]: "Remediate",
  [AgentAction.PATCH]: "Create patch",
  [AgentAction.TIMELINE]: "Update timeline",
  [AgentAction.POSTMORTEM]: "Draft postmortem",
  [AgentAction.RUNBOOK]: "Draft runbook",
  [AgentAction.ALERT_RULE]: "Propose alert rule",
};
export const AGENT_ACTIONS = Object.keys(ACTION_LABEL).map(Number) as AgentAction[];
export const actionLabel = (a: AgentAction) => (a === AgentAction.UNSPECIFIED ? "" : ACTION_LABEL[a]);

/** The values of an enum with these names, for example from the page address or from an event. Unknown names are left out. */
export function enumValues<E extends number>(type: EnumType<E>, names: string[]): E[] {
  return names.map((n) => type[n]).filter((v): v is E => typeof v === "number");
}

/** The name of an enum value as a word: IN_REVIEW gives "In review". */
export const enumLabel = <E extends number>(type: EnumType<E>, value: E) => titleCase(String(type[value]));
