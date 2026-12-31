import { ErrorResponse, UserManager } from "oidc-client-ts";

/** The OpenID Connect settings of this deployment. The front-end serves them as /config.json, so sign-in works while the back-end is down. */
export interface AuthConfig { issuer: string; clientId: string; scope: string }

export async function loadConfig(): Promise<AuthConfig> {
  const r = await fetch("/config.json", { cache: "no-store" });
  if (!r.ok) throw new Error(`config.json: ${r.status}`);
  return r.json() as Promise<AuthConfig>;
}

const CALLBACK = "/signin-callback";
let manager: UserManager | undefined;

/** Sign-in with the authorization code flow and PKCE. Tokens stay in session storage and renew with the refresh token. */
export function configure(cfg: AuthConfig): UserManager {
  manager ??= new UserManager({
    authority: cfg.issuer,
    client_id: cfg.clientId,
    scope: cfg.scope,
    redirect_uri: window.location.origin + CALLBACK,
    post_logout_redirect_uri: window.location.origin + "/",
    automaticSilentRenew: true,
  });
  return manager;
}

let renewal: Promise<string | undefined> | undefined;

/** The access token of the session. An expired one is renewed with the refresh token first, once for all calls that wait. */
export async function accessToken(): Promise<string | undefined> {
  const user = await manager?.getUser();
  if (!user?.expired) return user?.access_token;
  if (!user.refresh_token) return undefined;
  renewal ??= manager!.signinSilent()
    .then((renewed) => renewed?.access_token)
    // The identity provider refused: the person signs in again. Other errors (no network) go to the caller, who tries again.
    .catch((e: unknown) => { if (e instanceof ErrorResponse) return undefined; throw e; })
    .finally(() => { renewal = undefined; });
  return renewal;
}

const here = () => window.location.pathname + window.location.search;

export const signIn = () => manager?.signinRedirect({ state: here() });

/**
 * Signs in a person who has a session at the identity provider. It shows no login form: without a session, the callback gets an error.
 * It replaces the page in the browser history, so the back button does not start it again.
 */
export const signInWithSession = () => manager?.signinRedirect({ state: here(), prompt: "none", redirectMethod: "replace" });

export async function signOut() {
  await manager?.signoutRedirect().catch(() => manager?.removeUser());
}

/** The answers to `prompt=none` that ask for the person: the identity provider has no session to use (OpenID Connect Core, 3.1.2.6). */
const NEEDS_PERSON = new Set(["login_required", "interaction_required", "consent_required", "account_selection_required"]);

/** How a sign-in ended, and the page where it started. `needsPerson`: the identity provider has no session, so the person signs in. */
export interface SignInResult { outcome: "done" | "needsPerson" | "failed"; path: string }

/** Completes the sign-in on the callback path, undefined on each other path. A callback works only once. */
export async function completeSignIn(): Promise<SignInResult | undefined> {
  if (!manager || window.location.pathname !== CALLBACK) return undefined;
  const path = (state: unknown) => typeof state === "string" && state.startsWith("/") ? state : "/";
  try {
    const user = await manager.signinCallback();
    return { outcome: "done", path: path(user?.state) };
  } catch (e) {
    const answer = e instanceof ErrorResponse ? e : undefined;
    return { outcome: NEEDS_PERSON.has(answer?.error ?? "") ? "needsPerson" : "failed", path: path(answer?.state) };
  }
}
