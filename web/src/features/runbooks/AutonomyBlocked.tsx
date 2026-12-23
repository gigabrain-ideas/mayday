import { Link } from "react-router";
import { TriangleAlert } from "lucide-react";
import { Scope } from "@/gen/mayday/v1/policy_pb";

const AUTO_REMEDIATION = "agents.auto_remediation";

/** Approved runbooks act only when the team allows automatic agent remediation. */
export function AutonomyBlocked({ lockedBy }: { lockedBy?: Scope }) {
  const locked = !!lockedBy;
  const who = lockedBy === Scope.PROJECT ? "Project administrators" : "Organization administrators";
  return (
    <div role="status" className="mx-4 mb-3 flex gap-3 rounded-lg border border-warning/50 bg-warning-soft p-3 text-[13px]">
      <TriangleAlert className="mt-0.5 size-4 shrink-0" />
      <div className="space-y-2">
        <p className="font-medium">
          {locked
            ? `${who} turned off automatic agent remediation (${AUTO_REMEDIATION}) and locked it. Agents cannot follow the approved runbooks of this team alone.`
            : `Automatic agent remediation (${AUTO_REMEDIATION}) is off for this team. Agents cannot follow the approved runbooks of this team alone.`}
        </p>
        <ul className="list-disc space-y-1 pl-4">
          <li>When an alert fires that a runbook covers, Mayday starts no runbook run. Agents can only analyze the alert.</li>
          <li>When an agent resolves the alert, the alert stays in the escalation and pages until a person acknowledges it.</li>
          <li>When the built-in agent follows a runbook, Mayday refuses its next write step, and the agent raises the alert to a person.</li>
          <li>The approvals stay valid. Agents follow the runbooks again as soon as automatic remediation is on.</li>
        </ul>
        <p className="text-muted-foreground">
          {locked ? "To turn it on, ask an administrator to change it in " : "A team owner can turn it on for this team in "}
          <Link className="underline" to="/settings/policies">Settings · Policies</Link>.
        </p>
      </div>
    </div>
  );
}
