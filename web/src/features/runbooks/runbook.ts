import { RunbookStatus, type AgentRunbook } from "@/gen/mayday/v1/runbooks_pb";

export const STATUS: Record<RunbookStatus, { label: string; tone: "outline" | "success" | "neutral" }> = {
  [RunbookStatus.UNSPECIFIED]: { label: "", tone: "outline" },
  [RunbookStatus.DRAFT]: { label: "Draft", tone: "outline" }, [RunbookStatus.APPROVED]: { label: "Approved for agents", tone: "success" }, [RunbookStatus.REVOKED]: { label: "Revoked", tone: "neutral" },
};

export const matchText = (rb: AgentRunbook) => [
  rb.match?.source && `source ${rb.match.source}`,
  ...Object.entries(rb.match?.labels ?? {}).map(([k, v]) => `${k}=${v}`),
  rb.match?.fingerprint && `fingerprint ${rb.match.fingerprint}`,
].filter(Boolean).join(" · ");
