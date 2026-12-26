import { Field } from "@/components/ui";
import type { LlmFormState } from "@/features/settings/llm/useLlmForm";
import { PairRows } from "@/features/settings/llm/PairRows";

export function HeadersSection({ form }: { form: LlmFormState }) {
  const { managed, lockHint, headers, editHeaders } = form;
  return (
    <section className="space-y-3 border-t pt-4">
      <div className="eyebrow">Custom headers</div>
      <Field group label="Headers (optional)" hint={lockHint("headers", "Sent with every call to the provider and to MCP servers that use the agent identity, for example the agent ID from your agent registry.")}>
        <PairRows rows={headers} onChange={editHeaders} locked={managed("headers")} namePlaceholder="x-company-agent-id" addLabel="Add header" />
      </Field>
    </section>
  );
}
