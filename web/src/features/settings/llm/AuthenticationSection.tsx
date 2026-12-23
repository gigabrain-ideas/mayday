import { AuthStyle, ClientAuth, CredentialMode, GrantType } from "@/gen/mayday/v1/agents_pb";
import { Button, EnumSelect, Field, Input } from "@/components/ui";
import type { LlmFormState } from "@/features/settings/llm/useLlmForm";
import { PROVIDER_LABEL } from "@/features/settings/llm/providers";
import { PairRows } from "@/features/settings/llm/PairRows";

const CREDENTIALS: [CredentialMode, string][] = [
  [CredentialMode.NONE, "None"], [CredentialMode.STATIC, "Static API key"], [CredentialMode.OAUTH2, "OAuth 2.0 token (workload identity)"], [CredentialMode.FILE, "Token file"],
];

const AUTH_STYLES: [AuthStyle, string][] = [[AuthStyle.API_KEY, "x-api-key"], [AuthStyle.BEARER, "Authorization: Bearer"]];
const GRANTS: [GrantType, string][] = [[GrantType.CLIENT_CREDENTIALS, "Client credentials"], [GrantType.TOKEN_EXCHANGE, "Token exchange"]];
const CLIENT_AUTHS: [ClientAuth, string][] = [[ClientAuth.BASIC, "HTTP Basic (client_secret_basic)"], [ClientAuth.POST, "Form fields (client_secret_post)"]];

export function AuthenticationSection({ form }: { form: LlmFormState }) {
  const { view, draft, set, defaultAuthStyle, managed, lockHint, secretHint, removeSecret, apiKey, setApiKey, clientSecret, setClientSecret, params, editParams } = form;
  const exchange = draft.grant === GrantType.TOKEN_EXCHANGE;
  const hasSecret = view.hasClientSecret || clientSecret !== "";
  return (
    <section className="space-y-3 border-t pt-4">
      <div className="eyebrow">Authentication</div>
      <div className="grid gap-3 sm:grid-cols-2">
        <Field label="Credential source" hint={lockHint("credential")}>
          <EnumSelect type={CredentialMode} options={CREDENTIALS} value={draft.credential} disabled={managed("credential")} onChange={(v) => set("credential", v)} />
        </Field>
        {draft.credential !== CredentialMode.NONE && (
          <Field label="Auth header" hint={lockHint("authStyle", `The default for ${PROVIDER_LABEL[draft.provider]} is ${defaultAuthStyle(draft.provider) === AuthStyle.BEARER ? "Authorization: Bearer" : "x-api-key"}.`)}>
            <EnumSelect type={AuthStyle} options={AUTH_STYLES} value={draft.authStyle} disabled={managed("authStyle")} onChange={(v) => set("authStyle", v)} />
          </Field>
        )}
      </div>
      {draft.credential === CredentialMode.STATIC && (
        <Field label="API key" hint={secretHint("apiKey", view.hasApiKey, "Or set MAYDAY_LLM_API_KEY on the server.")}>
          <div className="flex gap-2">
            <Input type="password" value={apiKey} readOnly={managed("apiKey")} onChange={(e) => setApiKey(e.target.value)}
              placeholder={view.hasApiKey ? "••••••••" : "sk-..."} autoComplete="off" />
            {view.hasApiKey && !managed("apiKey") && <Button type="button" variant="ghost" onClick={() => removeSecret("apiKey")}>Remove</Button>}
          </div>
        </Field>
      )}
      {draft.credential === CredentialMode.OAUTH2 && (
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="Grant" hint={lockHint("grant", exchange ? "RFC 8693. The token file is the subject token." : "RFC 6749. Client secret or a workload identity token as client assertion.")}>
            <EnumSelect type={GrantType} options={GRANTS} value={draft.grant} disabled={managed("grant")} onChange={(v) => set("grant", v)} />
          </Field>
          <Field label="Issuer" hint={lockHint("issuer", "Mayday reads the token endpoint from the issuer metadata.")}>
            <Input value={draft.issuer} readOnly={managed("issuer")} onChange={(e) => set("issuer", e.target.value)} placeholder="https://idp.example.com" />
          </Field>
          <Field label="Token URL (optional)" hint={lockHint("tokenUrl", "Set it when the issuer publishes no metadata.")}>
            <Input value={draft.tokenUrl} readOnly={managed("tokenUrl")} onChange={(e) => set("tokenUrl", e.target.value)} placeholder="https://idp.example.com/oauth2/token" />
          </Field>
          <Field label={exchange ? "Client ID (optional)" : "Client ID"} hint={lockHint("clientId")}>
            <Input value={draft.clientId} readOnly={managed("clientId")} onChange={(e) => set("clientId", e.target.value)} />
          </Field>
          <Field label="Client secret" hint={secretHint("clientSecret", view.hasClientSecret, exchange ? "Optional." : "Leave empty to use a workload identity token.")}>
            <div className="flex gap-2">
              <Input type="password" value={clientSecret} readOnly={managed("clientSecret")} onChange={(e) => setClientSecret(e.target.value)}
                placeholder={view.hasClientSecret ? "••••••••" : ""} autoComplete="off" />
              {view.hasClientSecret && !managed("clientSecret") && <Button type="button" variant="ghost" onClick={() => removeSecret("clientSecret")}>Remove</Button>}
            </div>
          </Field>
          {hasSecret && (
            <Field label="Client authentication" hint={lockHint("clientAuth")}>
              <EnumSelect type={ClientAuth} options={CLIENT_AUTHS} value={draft.clientAuth} disabled={managed("clientAuth")} onChange={(v) => set("clientAuth", v)} />
            </Field>
          )}
          <Field label="Workload identity token file" hint={lockHint("assertionFile", "A token that the platform writes and rotates, for example a projected Kubernetes service account token.")}>
            <Input value={draft.assertionFile} readOnly={managed("assertionFile")} onChange={(e) => set("assertionFile", e.target.value)}
              placeholder="/var/run/secrets/mayday/workload-identity/token" />
          </Field>
          <Field label="Scope (optional)" hint={lockHint("scope")}>
            <Input value={draft.scope} readOnly={managed("scope")} onChange={(e) => set("scope", e.target.value)} placeholder="ai-gateway.invoke" />
          </Field>
          <Field group label="Token parameters (optional)" hint={lockHint("tokenParams", "Extra fields of the token request, for example audience or resource.")} className="sm:col-span-2">
            <PairRows rows={params} onChange={editParams} locked={managed("tokenParams")} namePlaceholder="audience" valuePlaceholder="https://ai-gateway.example.com" addLabel="Add parameter" />
          </Field>
        </div>
      )}
      {draft.credential === CredentialMode.FILE && (
        <Field label="Token file" hint={lockHint("tokenFile", "Another process writes and refreshes the token in this file. Mayday reads it before each call.")}>
          <Input value={draft.tokenFile} readOnly={managed("tokenFile")} onChange={(e) => set("tokenFile", e.target.value)} placeholder="/var/run/gateway/token" />
        </Field>
      )}
    </section>
  );
}
