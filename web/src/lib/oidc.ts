import { UserManager } from "oidc-client-ts";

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

export async function accessToken(): Promise<string | undefined> {
  const user = await manager?.getUser();
  return user && !user.expired ? user.access_token : undefined;
}

export const signIn = () => manager?.signinRedirect({ state: window.location.pathname + window.location.search });

export async function signOut() {
  await manager?.signoutRedirect().catch(() => manager?.removeUser());
}

/** Completes the sign-in on the callback path and returns the path to show next, or undefined on other paths. */
export async function completeSignIn(): Promise<string | undefined> {
  if (!manager || window.location.pathname !== CALLBACK) return undefined;
  const user = await manager.signinCallback();
  const next = typeof user?.state === "string" && user.state.startsWith("/") ? user.state : "/";
  window.history.replaceState(null, "", next);
  return next;
}
