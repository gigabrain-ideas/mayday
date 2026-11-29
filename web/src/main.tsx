import { lazy, StrictMode, Suspense, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { BrowserRouter, Navigate, Route, Routes } from "react-router";
import "./index.css";
import { ApiError, rpc, type Me } from "@/lib/api";
import { completeSignIn, configure, type AuthConfig } from "@/lib/oidc";
import { reconnectDelay } from "@/lib/hooks";
import { SessionProvider } from "@/lib/session";
import { ToastProvider } from "@/lib/toast";
import { startTelemetry } from "@/lib/telemetry";
import { TooltipProvider, Spinner } from "@/components/ui";
import { Layout } from "@/components/Layout";
import { LoginPage } from "@/pages/Login";
import { IncidentsPage } from "@/pages/Incidents";
import { IncidentPage } from "@/pages/Incident";
import { AlertsPage } from "@/pages/Alerts";
import { AlertPage } from "@/pages/Alert";
import { OnCallPage } from "@/pages/OnCall";

/** Reports and settings load on first use, so the first visit downloads only what responders need. */
const ReportsPage = lazy(() => import("@/pages/Reports").then((m) => ({ default: m.ReportsPage })));
const SettingsPage = lazy(() => import("@/pages/settings/Settings").then((m) => ({ default: m.SettingsPage })));

startTelemetry();

try {
  const t = localStorage.getItem("mayday.theme");
  if (t === "dark" || (!t && window.matchMedia("(prefers-color-scheme: dark)").matches)) document.documentElement.classList.add("dark");
} catch { /* storage blocked */ }

function Root() {
  const [me, setMe] = useState<Me | null | undefined>(undefined);
  // Only "unauthenticated" shows sign-in. Other errors (server restart, overload) keep the spinner and try again later.
  const loadMe = useCallback(() => {
    const load = (attempt: number): Promise<void> => rpc.auth.getAuthConfig<AuthConfig>().then(configure).then(completeSignIn).then(() => rpc.auth.getMe<Me>()).then(setMe).catch((e: unknown) => {
      if (!(e instanceof ApiError) || e.status === 401) setMe(null);
      else setTimeout(() => load(attempt + 1), reconnectDelay(attempt));
    });
    return load(0);
  }, []);
  useEffect(() => {
    loadMe();
    const off = () => setMe(null);
    window.addEventListener("mayday:unauthenticated", off);
    return () => window.removeEventListener("mayday:unauthenticated", off);
  }, [loadMe]);

  if (me === undefined) return <div className="flex h-screen items-center justify-center"><Spinner /></div>;
  if (me === null) return <LoginPage />;
  return (
    <SessionProvider me={me} onLogout={() => setMe(null)} onReloadMe={loadMe}>
      <Layout>
        <Suspense fallback={<div className="flex justify-center p-16"><Spinner /></div>}>
        <Routes>
          <Route path="/" element={<Navigate to="/incidents" replace />} />
          <Route path="/incidents" element={<IncidentsPage />} />
          <Route path="/incidents/:key" element={<IncidentPage />} />
          <Route path="/alerts" element={<AlertsPage />} />
          <Route path="/alerts/:id" element={<AlertPage />} />
          <Route path="/oncall" element={<OnCallPage />} />
          <Route path="/reports" element={<ReportsPage />} />
          <Route path="/settings/*" element={<SettingsPage />} />
          <Route path="*" element={<Navigate to="/incidents" replace />} />
        </Routes>
        </Suspense>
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
