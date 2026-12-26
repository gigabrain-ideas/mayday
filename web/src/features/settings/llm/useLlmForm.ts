import { useState } from "react";
import { ClientAuth, CredentialMode, GrantType, type LlmInput, type LlmView } from "@/gen/mayday/v1/agents_pb";
import { rpc } from "@/lib/api";
import type { HeaderRow } from "@/features/settings/llm/PairRows";

const EDITABLE = [
  "provider", "model", "baseUrl", "effort", "enabled", "authStyle", "credential", "tokenUrl", "issuer", "grant", "clientAuth", "clientId",
  "assertionFile", "tokenFile", "scope",
] as const;

/** The fields that this form changes. Unset fields keep their value on the server. */
type LlmChange = Partial<Omit<LlmInput, "$typeName" | "$unknown">>;

const rowsOf = (h: Record<string, string>): HeaderRow[] => Object.entries(h).map(([name, value]) => ({ name, value }));
const mapOf = (rows: HeaderRow[]) => Object.fromEntries(rows.filter((r) => r.name.trim()).map((r) => [r.name.trim(), r.value]));

/** The state of the LLM form. Only fields that the person changed go to the server, and never a field that the environment manages. */
export function useLlmForm(view: LlmView, onSaved: (v: LlmView) => void, onError: (e: unknown) => void) {
  const [draft, setDraft] = useState<LlmView>({
    ...view, credential: view.credential || CredentialMode.STATIC, grant: view.grant || GrantType.CLIENT_CREDENTIALS, clientAuth: view.clientAuth || ClientAuth.BASIC,
  });
  const [apiKey, setApiKey] = useState("");
  const [clientSecret, setClientSecret] = useState("");
  const [headers, setHeaders] = useState<HeaderRow[]>(rowsOf(view.headers));
  const [headersDirty, setHeadersDirty] = useState(false);
  const [params, setParams] = useState<HeaderRow[]>(rowsOf(view.tokenParams));
  const [paramsDirty, setParamsDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const managed = (f: string) => view.managedFields.includes(f);
  const lockHint = (f: string, hint?: string) => (managed(f) ? "Set by the environment" : hint);
  const set = <K extends keyof LlmView>(k: K, v: LlmView[K]) => setDraft((d) => ({ ...d, [k]: v }));
  const defaultAuthStyle = (p: string) => view.defaultAuthStyles[p];

  const submit = async (extra: LlmChange = {}) => {
    const changed = EDITABLE.filter((k) => !managed(k) && draft[k] !== view[k]).map((k) => [k, draft[k]]);
    const input: LlmChange = { ...extra, ...Object.fromEntries(changed) };
    if (apiKey && !managed("apiKey")) input.apiKey = apiKey;
    if (clientSecret && !managed("clientSecret")) input.clientSecret = clientSecret;
    if (headersDirty && !managed("headers")) {
      input.headers = mapOf(headers);
      input.replaceHeaders = true;
    }
    if (paramsDirty && !managed("tokenParams")) {
      input.tokenParams = mapOf(params);
      input.replaceTokenParams = true;
    }
    setBusy(true);
    try { onSaved(await rpc.agents.updateLlm(input)); } catch (e) { onError(e); } finally { setBusy(false); }
  };

  const setProvider = (p: string) => setDraft((d) => ({
    ...d, provider: p, authStyle: !managed("authStyle") && d.authStyle === defaultAuthStyle(d.provider) ? defaultAuthStyle(p) : d.authStyle,
  }));
  const editHeaders = (next: HeaderRow[]) => { setHeaders(next); setHeadersDirty(true); };
  const editParams = (next: HeaderRow[]) => { setParams(next); setParamsDirty(true); };
  const secretHint = (f: "apiKey" | "clientSecret", isSet: boolean, unset: string) =>
    managed(f) ? "Set by the environment" : isSet ? "A value is set. Enter a new one to replace it." : unset;
  const removeSecret = (f: "apiKey" | "clientSecret") => submit({ [f]: "" });

  return {
    view, draft, set, setProvider, defaultAuthStyle, managed, lockHint, secretHint, removeSecret, submit, busy,
    apiKey, setApiKey, clientSecret, setClientSecret, headers, editHeaders, params, editParams,
  };
}

export type LlmFormState = ReturnType<typeof useLlmForm>;
