import { useCallback, useEffect, useState } from "react";
import { Code, ConnectError } from "@connectrpc/connect";
import type { Me } from "@/gen/mayday/v1/identity_pb";
import { rpc } from "@/lib/api";
import { reconnectDelay } from "@/lib/live";
import { completeSignIn, configure, loadConfig } from "@/lib/oidc";

/** The signed-in person: undefined while Mayday finds out, null when nobody is signed in. */
export function useMe() {
  const [me, setMe] = useState<Me | null | undefined>(undefined);
  const [unavailable, setUnavailable] = useState(false);
  const [signInFailed, setSignInFailed] = useState(false);
  // Only "unauthenticated" shows sign-in. Other errors (back-end down, restart, overload) show that Mayday is unavailable and try again later.
  const loadMe = useCallback(() => {
    const load = async (attempt: number): Promise<void> => {
      try {
        configure(await loadConfig());
        if (!(await completeSignIn())) setSignInFailed(true);
        setMe(await rpc.auth.getMe({}));
        setUnavailable(false);
      } catch (e) {
        const signedOut = e instanceof ConnectError && e.code === Code.Unauthenticated;
        if (signedOut) setMe(null);
        else setTimeout(() => load(attempt + 1), reconnectDelay(attempt));
        setUnavailable(!signedOut);
      }
    };
    return load(0);
  }, []);
  useEffect(() => {
    loadMe();
    const off = () => setMe(null);
    window.addEventListener("mayday:unauthenticated", off);
    return () => window.removeEventListener("mayday:unauthenticated", off);
  }, [loadMe]);
  return { me, unavailable, signInFailed, reload: loadMe, signedOut: useCallback(() => setMe(null), []) };
}
