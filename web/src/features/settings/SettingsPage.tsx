import { NavLink, Navigate, Route, Routes } from "react-router";
import { useSession } from "@/lib/session";
import { cn } from "@/lib/utils";
import { PageHeader } from "@/components/PageHeader";
import { AgentsPage } from "@/features/settings/agents/AgentsPage";
import { AuditPage } from "@/features/settings/audit/AuditPage";
import { DirectoryPage } from "@/features/settings/directory/DirectoryPage";
import { LlmPage } from "@/features/settings/llm/LlmPage";
import { McpPage } from "@/features/settings/mcp/McpPage";
import { ChangeRequestsPage } from "@/features/settings/policies/ChangeRequestsPage";
import { PoliciesPage } from "@/features/settings/policies/PoliciesPage";
import { UsersPage } from "@/features/settings/users/UsersPage";

export function SettingsPage() {
  const { isAdmin } = useSession();
  const tabs = [
    { to: "policies", label: "Policies" },
    { to: "requests", label: "Change requests" },
    { to: "agents", label: "Agents" },
    { to: "llm", label: "LLM provider", admin: true },
    { to: "mcp", label: "MCP" },
    { to: "directory", label: "Teams & projects" },
    { to: "users", label: "Users" },
    { to: "audit", label: "Audit", admin: true },
  ].filter((t) => !t.admin || isAdmin);
  return (
    <>
      <PageHeader title="Settings" eyebrow={isAdmin ? "Administrator" : "Configuration"} />
      <nav className="mb-5 flex gap-1 overflow-x-auto border-b">
        {tabs.map((t) => (
          <NavLink key={t.to} to={`/settings/${t.to}`}
            className={({ isActive }) => cn("-mb-px whitespace-nowrap border-b-2 px-3 py-2 text-[11.5px] font-medium uppercase tracking-wider transition-colors duration-150",
              isActive ? "border-foreground text-foreground" : "border-transparent text-muted-foreground hover:text-foreground")}>
            {t.label}
          </NavLink>
        ))}
      </nav>
      <Routes>
        <Route index element={<Navigate to="policies" replace />} />
        <Route path="policies" element={<PoliciesPage />} />
        <Route path="requests" element={<ChangeRequestsPage />} />
        <Route path="agents" element={<AgentsPage />} />
        <Route path="llm" element={<LlmPage />} />
        <Route path="mcp" element={<McpPage />} />
        <Route path="directory" element={<DirectoryPage />} />
        <Route path="users" element={<UsersPage />} />
        <Route path="audit" element={<AuditPage />} />
      </Routes>
    </>
  );
}
