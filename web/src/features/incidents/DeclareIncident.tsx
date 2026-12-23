import { useState } from "react";
import { useNavigate } from "react-router";
import { Plus, Siren } from "lucide-react";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { rpc } from "@/lib/api";
import { SEVERITIES } from "@/lib/enums";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { fromLocalInput } from "@/lib/utils";
import { Button, Dialog, DialogContent, Field, Input, MultiSelect, EnumSelect, Spinner, Textarea } from "@/components/ui";
import { DictateButton } from "@/components/DictateButton";
import { PersonSelect } from "@/components/PersonSelect";

export function DeclareIncident() {
  const { teams } = useSession();
  const nav = useNavigate();
  const toast = useToast();
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [form, setForm] = useState({ title: "", description: "", severity: Severity.SEV2, teamIds: [] as string[], commanderId: "", impactStartedAt: "" });

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (form.teamIds.length === 0) return toast.show("Select at least one responder team.", "error");
    setBusy(true);
    try {
      const inc = await rpc.incidents.declareIncident({
        ...form, commanderId: form.commanderId || undefined, impactStartedAt: fromLocalInput(form.impactStartedAt),
      });
      setOpen(false);
      nav(`/incidents/${inc.key}`);
    } catch (err) {
      toast.error(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <Button onClick={() => setOpen(true)}><Plus /> Declare incident</Button>
      <DialogContent title="Declare an incident" description="Tell responders what is happening. You can change everything later.">
        <form onSubmit={submit} className="space-y-4">
          <Field label="Title"><Input value={form.title} onChange={(e) => setForm({ ...form, title: e.target.value })} placeholder="Checkout returns errors" required autoFocus /></Field>
          <Field label="What is happening">
            <div className="flex gap-2">
              <Textarea value={form.description} onChange={(e) => setForm({ ...form, description: e.target.value })} placeholder="Symptoms, scope, first observations" />
              <DictateButton onText={(t) => setForm((f) => ({ ...f, description: (f.description ? f.description + " " : "") + t }))} />
            </div>
          </Field>
          <div className="grid grid-cols-2 gap-3">
            <Field label="Severity">
              <EnumSelect type={Severity} options={SEVERITIES.map((s) => [s, Severity[s]])} value={form.severity} onChange={(severity) => setForm({ ...form, severity })} />
            </Field>
            <Field label="Impact started">
              <Input type="datetime-local" value={form.impactStartedAt} onChange={(e) => setForm({ ...form, impactStartedAt: e.target.value })} />
            </Field>
          </div>
          <Field group label="Responder teams">
            <MultiSelect label="Teams" allLabel="Select" value={form.teamIds} onChange={(v) => setForm({ ...form, teamIds: v })} options={teams.map((t) => ({ value: t.id, label: t.name }))} />
          </Field>
          <Field label="Incident commander">
            <PersonSelect label="Incident commander" placeholder="Not assigned" value={form.commanderId} onPick={(id) => setForm({ ...form, commanderId: id })} />
          </Field>
          <div className="flex justify-end gap-2 pt-2">
            <Button type="button" variant="ghost" onClick={() => setOpen(false)}>Cancel</Button>
            <Button type="submit" disabled={busy}>{busy ? <Spinner /> : <Siren />} Declare</Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}
