import { lazy, Suspense } from "react";
import { Navigate, Route, Routes, useLocation } from "react-router";
import { SessionProvider } from "@/lib/session";
import { ErrorBoundary } from "@/components/ErrorBoundary";
import { Layout } from "@/components/Layout";
import { Spinner } from "@/components/ui";
import { LoginPage } from "@/features/auth/LoginPage";
import { IncidentsPage } from "@/features/incidents/IncidentsPage";
import { IncidentPage } from "@/features/incidents/IncidentPage";
import { AlertsPage } from "@/features/alerts/AlertsPage";
import { AlertPage } from "@/features/alerts/AlertPage";
import { OnCallPage } from "@/features/oncall/OnCallPage";
import { RunbookLinkPage } from "@/features/runbooks/RunbookLinkPage";
import { useMe } from "@/features/auth/useMe";

/** Reports and settings load on first use, so the first visit downloads only what responders need. */
const ReportsPage = lazy(() => import("@/features/reports/ReportsPage").then((m) => ({ default: m.ReportsPage })));
const SettingsPage = lazy(() => import("@/features/settings/SettingsPage").then((m) => ({ default: m.SettingsPage })));

export function App() {
  const { pathname } = useLocation();
  const { me, unavailable, signInFailed, reload, signedOut } = useMe();

  if (me === undefined) return (
    <div className="flex h-screen flex-col items-center justify-center gap-3" role="status">
      <Spinner />
      {unavailable && <p className="text-sm text-muted-foreground">Mayday is unavailable. Trying again…</p>}
    </div>
  );
  if (me === null) return <LoginPage failed={signInFailed} />;
  return (
    <SessionProvider me={me} onLogout={signedOut} onReloadMe={reload}>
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
