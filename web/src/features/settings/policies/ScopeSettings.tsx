import { useState } from "react";
import { Code, ConnectError } from "@connectrpc/connect";
import { Enforcement, Scope, type SettingDef } from "@/gen/mayday/v1/policy_pb";
import { rpc } from "@/lib/api";
import { useLiveQuery } from "@/lib/hooks";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { LoadFailed } from "@/components/LoadFailed";
import { Card, Spinner } from "@/components/ui";
import { SettingRow } from "@/features/settings/policies/SettingRow";
import { RequestChange } from "@/features/settings/policies/RequestChange";

/** The settings of one level. The caller gives each level its own key: no value of one level stays on the screen of the next. */
export function Settings({ scope, scopeId }: { scope: Scope; scopeId: string }) {
  const { isAdmin } = useSession();
  const toast = useToast();
  const [request, setRequest] = useState<{ def: SettingDef; value: string } | null>(null);
  const { data, error, reload } = useLiveQuery(() => rpc.policy.getSettings({ scope, scopeId }), [scope, scopeId], ["setting.changed"]);

  const save = async (def: SettingDef, value: string, enforcement: Enforcement) => {
    try {
      await rpc.policy.setSetting({ scope, scopeId, key: def.key, value, enforcement });
      reload();
    } catch (e) {
      if (ConnectError.from(e).code === Code.FailedPrecondition) setRequest({ def, value });
      else toast.error(e);
    }
  };
  const clear = async (key: string) => {
    try { await rpc.policy.clearSetting({ scope, scopeId, key }); reload(); } catch (e) { toast.error(e); }
  };

  if (error && !data) return <Card><LoadFailed what="settings" error={error} onRetry={reload} /></Card>;
  if (!data) return <div className="flex justify-center p-10"><Spinner /></div>;
  return (
    <>
      <Card className="divide-y">
        {data.schema.filter((d) => d.scopes.includes(scope)).map((def) => {
          const eff = data.effective.find((e) => e.key === def.key)!;
          const own = data.raw.find((r) => r.key === def.key);
          // A saved, reset or remotely changed value gives the row new inputs.
          return (
            <SettingRow key={[def.key, own?.value, own?.enforcement, eff.value].join("|")} def={def} eff={eff} own={own?.value} ownEnforcement={own?.enforcement ?? Enforcement.NONE}
              exception={own?.exception} isAdmin={isAdmin} lockedHere={eff.enforcement !== Enforcement.NONE && eff.enforcedBy !== scope}
              onSave={(v, enf) => save(def, v, enf)} onClear={() => clear(def.key)} onRequest={(v) => setRequest({ def, value: v })} />
          );
        })}
      </Card>
      {request && <RequestChange def={request.def} proposed={request.value} scope={scope} scopeId={scopeId} onClose={() => setRequest(null)} />}
    </>
  );
}
