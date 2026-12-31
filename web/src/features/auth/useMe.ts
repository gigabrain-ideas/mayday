import { useCallback, useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { Code, ConnectError } from "@connectrpc/connect";
import type { Me } from "@/gen/mayday/v1/identity_pb";
import { rpc } from "@/lib/api";
import { reconnectDelay } from "@/lib/live";
import { completeSignIn, configure, loadConfig, signInWithSession } from "@/lib/oidc";

/** The signed-in person: undefined while Mayday finds out, null when nobody is signed in. */
export function useMe() {
  const [me, setMe] = useState<Me | null | undefined>(undefined);
  const [unavailable, setUnavailable] = useState(false);
  const [signInFailed, setSignInFailed] = useState(false);
  const navigate = useRef(useNavigate());
  // Mayday asks the identity provider for a session once, when the page opens, and shows the sign-in page only after the answer.
  const askForSession = useRef(true);
  // Only "unauthenticated" shows sign-in. Other errors (back-end down, restart, overload) show that Mayday is unavailable and try again later.
  const loadMe = useCallback(() => {
    const load = async (attempt: number): Promise<void> => {
      try {
        configure(await loadConfig());
        const signIn = await completeSignIn();
        if (signIn) {
          askForSession.current = false;
          setSignInFailed(signIn.failed);
          void navigate.current(signIn.path, { replace: true });
        }
        setMe(await rpc.auth.getMe({}));
        askForSession.current = false;
        setUnavailable(false);
      } catch (e) {
        const signedOut = e instanceof ConnectError && e.code === Code.Unauthenticated;
        if (signedOut && askForSession.current) {
          askForSession.current = false;
          await signInWithSession().catch(() => setMe(null));
        } else if (signedOut) setMe(null);
        else setTimeout(() => load(attempt + 1), reconnectDelay(attempt));
        setUnavailable(!signedOut);
      }
    };
    return load(0);
  }, []);
  useEffect(() => {
    loadMe();
    const off = () => { if (!askForSession.current) setMe(null); };
    window.addEventListener("mayday:unauthenticated", off);
    return () => window.removeEventListener("mayday:unauthenticated", off);
  }, [loadMe]);
  return { me, unavailable, signInFailed, reload: loadMe, signedOut: useCallback(() => setMe(null), []) };
}
