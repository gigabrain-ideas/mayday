import { useState } from "react";
import { Scope } from "@/gen/mayday/v1/policy_pb";
import { enumLabel } from "@/lib/enums";
import { useSession } from "@/lib/session";
import { Card, Empty, NativeSelect } from "@/components/ui";
import { Settings } from "@/features/settings/policies/ScopeSettings";

export function PoliciesPage() {
  const { teams, projects } = useSession();
  const [scope, setScope] = useState(Scope.ORG);
  const [scopeId, setScopeId] = useState("");
  const ready = scope === Scope.ORG || !!scopeId;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center gap-2">
        <div className="inline-flex rounded-full border bg-card p-0.5">
          {[Scope.ORG, Scope.PROJECT, Scope.TEAM].map((s) => (
            <button key={s} onClick={() => { setScope(s); setScopeId(""); }}
              className={`h-8 rounded-full px-4 text-[11.5px] font-medium uppercase tracking-wider ${scope === s ? "bg-primary text-primary-foreground" : "text-muted-foreground hover:text-foreground"}`}>
              {s === Scope.ORG ? "Organization" : enumLabel(Scope, s)}
            </button>
          ))}
        </div>
        {scope !== Scope.ORG && (
          <NativeSelect value={scopeId} onChange={(e) => setScopeId(e.target.value)} className="w-64" aria-label={enumLabel(Scope, scope)}>
            <option value="">Select a {Scope[scope].toLowerCase()}</option>
            {(scope === Scope.TEAM ? teams : projects).map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}
          </NativeSelect>
        )}
        <p className="w-full text-[12px] text-muted-foreground">
          Teams inherit from their project, and projects from the organization. Administrators can lock a setting or set a minimum that lower levels cannot weaken.
        </p>
      </div>
      {ready ? <Settings key={`${scope}:${scopeId}`} scope={scope} scopeId={scope === Scope.ORG ? "org" : scopeId} />
        : <Card><Empty title={`Select a ${Scope[scope].toLowerCase()}`} /></Card>}
    </div>
  );
}
