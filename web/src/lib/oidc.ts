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

export const signIn = () => manager?.signinRedirect({ state: window.location.pathname + window.location.search });

export async function signOut() {
  await manager?.signoutRedirect().catch(() => manager?.removeUser());
}

/** Completes the sign-in on the callback path. False when it failed: a callback works only once, so the person starts again. */
export async function completeSignIn(): Promise<boolean> {
  if (!manager || window.location.pathname !== CALLBACK) return true;
  try {
    const user = await manager.signinCallback();
    window.history.replaceState(null, "", typeof user?.state === "string" && user.state.startsWith("/") ? user.state : "/");
    return true;
  } catch {
    window.history.replaceState(null, "", "/");
    return false;
  }
}
