import { toJsonString } from "@bufbuild/protobuf";
import { LlmViewSchema } from "@/gen/mayday/v1/agents_pb";
import { rpc } from "@/lib/api";
import { useQuery } from "@/lib/hooks";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { Spinner } from "@/components/ui";
import { LlmForm } from "@/features/settings/llm/LlmForm";

export function LlmPage() {
  const toast = useToast();
  const { reloadMe } = useSession();
  const { data, setData } = useQuery(() => rpc.agents.getLlm({}), []);
  if (!data) return <div className="flex justify-center p-10"><Spinner /></div>;
  return (
    <LlmForm key={toJsonString(LlmViewSchema, data)} view={data} onSaved={(v) => { setData(v); reloadMe(); toast.show("LLM provider saved.", "success"); }} onError={toast.error} />
  );
}
