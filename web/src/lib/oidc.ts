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
  if (manager) return manager;
  manager = new UserManager({
    authority: cfg.issuer,
    client_id: cfg.clientId,
    scope: cfg.scope,
    redirect_uri: window.location.origin + CALLBACK,
    post_logout_redirect_uri: window.location.origin + "/",
    automaticSilentRenew: true,
    requestTimeoutInSeconds: 10,
  });
  manager.events.addUserLoaded(() => { window.dispatchEvent(new Event("mayday:token-renewed")); });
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

/** Set while the person is signed out in this tab. A provider with no end-session endpoint keeps its session, and Mayday must not use it. */
const SIGNED_OUT = "mayday.signed-out";

export function signIn() {
  sessionStorage.removeItem(SIGNED_OUT);
  return manager?.signinRedirect({ state: here() });
}

/**
 * Signs in a person who has a session at the identity provider. It shows no login form: without a session, the callback gets an error.
 * It replaces the page in the browser history, so the back button does not start it again.
 */
export async function signInWithSession() {
  if (sessionStorage.getItem(SIGNED_OUT)) throw new Error("The person signed out");
  await manager?.signinRedirect({ state: here(), prompt: "none", redirectMethod: "replace" });
}

export async function signOut() {
  sessionStorage.setItem(SIGNED_OUT, "true");
  await manager?.signoutRedirect().catch(() => manager?.removeUser());
}

/** The answers to `prompt=none` that ask for the person: the identity provider has no session to use (OpenID Connect Core, 3.1.2.6). */
const NEEDS_PERSON = new Set(["login_required", "interaction_required", "consent_required", "account_selection_required"]);

/** Completes the sign-in on the callback path and gives the page where it started. Undefined on each other path. A callback works only once. */
export async function completeSignIn(): Promise<{ failed: boolean; path: string } | undefined> {
  if (!manager || window.location.pathname !== CALLBACK) return undefined;
  const path = (state: unknown) => typeof state === "string" && /^\/(?!\/)/.test(state) ? state : "/";
  try {
    const user = await manager.signinCallback();
    return { failed: false, path: path(user?.state) };
  } catch (e) {
    const answer = e instanceof ErrorResponse ? e : undefined;
    return { failed: !NEEDS_PERSON.has(answer?.error ?? ""), path: path(answer?.state) };
  }
}
