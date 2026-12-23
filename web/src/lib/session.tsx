import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from "react";
import { items, rpc, type Me, type Page, type Project, type Team } from "./api";
import { useLive } from "./hooks";
import { closeLive, RELOAD_SPREAD } from "./live";
import { signOut } from "./oidc";
import { forgetPeople } from "./people";

interface Session {
  me: Me;
  teams: Team[];
  projects: Project[];
  teamName(id: string): string;
  isAdmin: boolean;
  canWrite: boolean;
  reloadDirectory(): void;
  reloadMe(): void;
  logout(): void;
}

const Ctx = createContext<Session | null>(null);

export function SessionProvider({ me, onLogout, onReloadMe, children }: { me: Me; onLogout: () => void; onReloadMe: () => void; children: ReactNode }) {
  const [teams, setTeams] = useState<Team[]>([]);
  const [projects, setProjects] = useState<Project[]>([]);
  const reloadDirectory = useCallback(() => {
    items(rpc.directory.listTeams<Page<Team>>()).then(setTeams).catch(() => {});
    items(rpc.directory.listProjects<Page<Project>>()).then(setProjects).catch(() => {});
    forgetPeople();
  }, []);
  useEffect(reloadDirectory, [reloadDirectory]);
  useLive({ types: ["agent.changed"] }, (t) => t === "agent.changed", onReloadMe, RELOAD_SPREAD);

  const value = useMemo<Session>(() => {
    const teamById = new Map(teams.map((t) => [t.id, t]));
    return {
      me, teams, projects,
      teamName: (id) => teamById.get(id)?.name ?? id.slice(0, 8),
      isAdmin: me.canAdminister,
      canWrite: me.canWrite,
      reloadDirectory,
      reloadMe: onReloadMe,
      logout: async () => {
        closeLive();
        onLogout();
        await signOut();
      },
    };
  }, [me, teams, projects, reloadDirectory, onLogout, onReloadMe]);
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useSession() {
  const c = useContext(Ctx);
  if (!c) throw new Error("SessionProvider missing");
  return c;
}
