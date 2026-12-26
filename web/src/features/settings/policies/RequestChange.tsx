import { useState } from "react";
import { Scope, type SettingDef } from "@/gen/mayday/v1/policy_pb";
import { rpc } from "@/lib/api";
import { useToast } from "@/lib/toast";
import { Button, Dialog, DialogContent, Field, Textarea } from "@/components/ui";
import { ValueInput } from "@/features/settings/policies/ValueInput";

export function RequestChange({ def, proposed, scope, scopeId, onClose }: { def: SettingDef; proposed: string; scope: Scope; scopeId: string; onClose: () => void }) {
  const toast = useToast();
  const [value, setValue] = useState(proposed);
  const [reason, setReason] = useState("");
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent title="Request a change" description={`An administrator reviews requests for “${def.label}”. If approved, the value applies as an exception at this level.`}>
        <form className="space-y-4" onSubmit={async (e) => {
          e.preventDefault();
          try {
            await rpc.policy.requestChange({ scope, scopeId, key: def.key, value, reason });
            toast.show("Request sent to the administrators.", "success");
            onClose();
          } catch (err) { toast.error(err); }
        }}>
          <Field label="Proposed value"><ValueInput def={def} value={value} onChange={setValue} /></Field>
          <Field label="Reason"><Textarea value={reason} onChange={(e) => setReason(e.target.value)} placeholder="Why does this team need a different value?" required /></Field>
          <div className="flex justify-end gap-2"><Button type="button" variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit">Send request</Button></div>
        </form>
      </DialogContent>
    </Dialog>
  );
}
