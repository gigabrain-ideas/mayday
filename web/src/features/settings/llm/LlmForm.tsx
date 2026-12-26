import { TriangleAlert } from "lucide-react";
import type { LlmView } from "@/gen/mayday/v1/agents_pb";
import { dateTime } from "@/lib/utils";
import { Badge, Button, Card, Spinner, Switch } from "@/components/ui";
import { useLlmForm } from "@/features/settings/llm/useLlmForm";
import { PROVIDER_LABEL } from "@/features/settings/llm/providers";
import { ProviderSection } from "@/features/settings/llm/ProviderSection";
import { AuthenticationSection } from "@/features/settings/llm/AuthenticationSection";
import { HeadersSection } from "@/features/settings/llm/HeadersSection";

export function LlmForm({ view, onSaved, onError }: { view: LlmView; onSaved: (v: LlmView) => void; onError: (e: unknown) => void }) {
  const form = useLlmForm(view, onSaved, onError);
  const { draft, set, managed, submit, busy } = form;
  return (
    <Card className="max-w-3xl p-5">
      <form className="space-y-5" onSubmit={(e) => { e.preventDefault(); submit(); }}>
        <div className="flex items-center gap-2">
          <span className="font-medium">{PROVIDER_LABEL[view.provider] ?? view.provider}</span>
          {view.ready ? <Badge tone="success">Ready</Badge> : <Badge tone="warning">Not ready</Badge>}
          {view.pausedUntil && <Badge tone="warning">Paused</Badge>}
        </div>
        {view.pausedUntil && (
          <div role="status" className="flex gap-3 rounded-lg border border-warning/50 bg-warning-soft p-3">
            <TriangleAlert className="mt-0.5 size-4 shrink-0" />
            <div>
              <p>The AI gateway budget of the agent is used up. The agent is paused until {dateTime(view.pausedUntil)}. Save these settings to resume it now.</p>
              {view.pauseReason && <p className="mt-1 text-[12px] text-muted-foreground">{view.pauseReason}</p>}
            </div>
          </div>
        )}
        <p className="text-muted-foreground">
          The built-in agent uses this provider to analyze alerts, keep timelines complete, and draft postmortems and runbooks. Mayday stores secrets
          encrypted and never shows them again. Incidents and alerts work without a provider.
        </p>

        <ProviderSection form={form} />
        <AuthenticationSection form={form} />
        <HeadersSection form={form} />

        <div className="flex items-center justify-between border-t pt-4">
          <label className="flex items-center gap-2">
            <Switch checked={draft.enabled} disabled={managed("enabled")} onCheckedChange={(c) => set("enabled", c)} /> Enabled
            {managed("enabled") && <span className="text-[11px] text-muted-foreground">Set by the environment</span>}
          </label>
          <Button type="submit" disabled={busy}>{busy && <Spinner />} Save</Button>
        </div>
      </form>
    </Card>
  );
}
