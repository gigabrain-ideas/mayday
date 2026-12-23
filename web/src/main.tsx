import { lazy, StrictMode, Suspense, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { BrowserRouter, Navigate, Route, Routes, useLocation } from "react-router";
import "./index.css";
import { Code, ConnectError } from "@connectrpc/connect";
import type { Me } from "@/gen/mayday/v1/identity_pb";
import { rpc } from "@/lib/api";
import { completeSignIn, configure, loadConfig } from "@/lib/oidc";
import { reconnectDelay } from "@/lib/live";
import { SessionProvider } from "@/lib/session";
import { ToastProvider } from "@/lib/toast";
import { startTelemetry } from "@/lib/telemetry";
import { TooltipProvider, Spinner } from "@/components/ui";
import { ErrorBoundary } from "@/components/ErrorBoundary";
import { Layout } from "@/components/Layout";
import { LoginPage } from "@/features/auth/LoginPage";
import { IncidentsPage } from "@/features/incidents/IncidentsPage";
import { IncidentPage } from "@/features/incidents/IncidentPage";
import { AlertsPage } from "@/features/alerts/AlertsPage";
import { AlertPage } from "@/features/alerts/AlertPage";
import { OnCallPage } from "@/features/oncall/OnCallPage";
import { RunbookLinkPage } from "@/features/runbooks/RunbookLinkPage";

/** Reports and settings load on first use, so the first visit downloads only what responders need. */
const ReportsPage = lazy(() => import("@/features/reports/ReportsPage").then((m) => ({ default: m.ReportsPage })));
const SettingsPage = lazy(() => import("@/features/settings/SettingsPage").then((m) => ({ default: m.SettingsPage })));

startTelemetry();

try {
  const t = localStorage.getItem("mayday.theme");
  if (t === "dark" || (!t && window.matchMedia("(prefers-color-scheme: dark)").matches)) document.documentElement.classList.add("dark");
} catch { /* storage blocked */ }

function Root() {
  const { pathname } = useLocation();
  const [me, setMe] = useState<Me | null | undefined>(undefined);
  const [unavailable, setUnavailable] = useState(false);
  const [signInFailed, setSignInFailed] = useState(false);
  // Only "unauthenticated" shows sign-in. Other errors (back-end down, restart, overload) show that Mayday is unavailable and try again later.
  const loadMe = useCallback(() => {
    const load = (attempt: number): Promise<void> => loadConfig().then(configure).then(completeSignIn).then((ok) => { if (!ok) setSignInFailed(true); return rpc.auth.getMe({}); }).then((m) => { setUnavailable(false); setMe(m); }).catch((e: unknown) => {
      if (e instanceof ConnectError && e.code === Code.Unauthenticated) { setUnavailable(false); setMe(null); return; }
      setUnavailable(true);
      setTimeout(() => load(attempt + 1), reconnectDelay(attempt));
    });
    return load(0);
  }, []);
  useEffect(() => {
    loadMe();
    const off = () => setMe(null);
    window.addEventListener("mayday:unauthenticated", off);
    return () => window.removeEventListener("mayday:unauthenticated", off);
  }, [loadMe]);

  if (me === undefined) return (
    <div className="flex h-screen flex-col items-center justify-center gap-3" role="status">
      <Spinner />
      {unavailable && <p className="text-sm text-muted-foreground">Mayday is unavailable. Trying again…</p>}
    </div>
  );
  if (me === null) return <LoginPage failed={signInFailed} />;
  return (
    <SessionProvider me={me} onLogout={() => setMe(null)} onReloadMe={loadMe}>
      <Layout>
        <ErrorBoundary page={pathname}>
        <Suspense fallback={<div className="flex justify-center p-16"><Spinner /></div>}>
        <Routes>
          <Route path="/" element={<Navigate to="/incidents" replace />} />
          <Route path="/incidents" element={<IncidentsPage />} />
          <Route path="/incidents/:key" element={<IncidentPage />} />
          <Route path="/alerts" element={<AlertsPage />} />
          <Route path="/alerts/:id" element={<AlertPage />} />
          <Route path="/oncall" element={<OnCallPage />} />
          <Route path="/runbooks/:id" element={<RunbookLinkPage />} />
          <Route path="/reports" element={<ReportsPage />} />
          <Route path="/settings/*" element={<SettingsPage />} />
          <Route path="*" element={<Navigate to="/incidents" replace />} />
        </Routes>
        </Suspense>
        </ErrorBoundary>
      </Layout>
    </SessionProvider>
  );
}

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <BrowserRouter>
      <ToastProvider>
        <TooltipProvider>
          <Root />
        </TooltipProvider>
      </ToastProvider>
    </BrowserRouter>
  </StrictMode>,
);
