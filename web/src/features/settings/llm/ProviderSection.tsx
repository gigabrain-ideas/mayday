import { Field, Input, NativeSelect } from "@/components/ui";
import type { LlmFormState } from "@/features/settings/llm/useLlmForm";

export function ProviderSection({ form }: { form: LlmFormState }) {
  const { view, draft, set, setProvider, managed, lockHint } = form;
  return (
    <section className="space-y-3">
      <div className="eyebrow">Provider</div>
      <div className="grid gap-3 sm:grid-cols-2">
        <Field label="API" hint={lockHint("provider", "The protocol of the base URL.")}>
          <NativeSelect value={draft.provider} disabled={managed("provider")} onChange={(e) => setProvider(e.target.value)}>
            <option value="anthropic">Anthropic</option><option value="openai">OpenAI-compatible</option>
          </NativeSelect>
        </Field>
        <Field label="Model" hint={lockHint("model")}>
          <Input value={draft.model} readOnly={managed("model")} onChange={(e) => set("model", e.target.value)} />
        </Field>
        <Field label="Base URL (optional)" hint={lockHint("baseUrl", "For an AI gateway or proxy in your network.")}>
          <Input value={draft.baseUrl} readOnly={managed("baseUrl")} onChange={(e) => set("baseUrl", e.target.value)}
            placeholder={draft.provider === "openai" ? "https://ai-gateway.example.com/v1" : "https://api.anthropic.com"} />
        </Field>
        <Field label="Effort" hint={lockHint("effort")}>
          <NativeSelect value={draft.effort} disabled={managed("effort")} onChange={(e) => set("effort", e.target.value)}>
            {view.efforts.map((x) => <option key={x}>{x}</option>)}
          </NativeSelect>
        </Field>
      </div>
    </section>
  );
}
