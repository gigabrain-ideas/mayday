import { useState } from "react";
import { Link2, Plus, Trash2 } from "lucide-react";
import type { Team } from "@/gen/mayday/v1/directory_pb";
import { rpc } from "@/lib/api";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { Button, Card, CardHeader, Dialog, Empty, Input, NativeSelect } from "@/components/ui";
import { GroupLinks } from "@/features/settings/directory/GroupLinks";

export function DirectoryPage() {
  const { teams, projects, isAdmin, reloadDirectory } = useSession();
  const toast = useToast();
  const [team, setTeam] = useState({ name: "", projectId: "" });
  const [project, setProject] = useState("");
  const [linking, setLinking] = useState<Team | null>(null);
  const run = (p: Promise<unknown>) => p.then(reloadDirectory).catch(toast.error);
  return (
    <div className="grid gap-5 xl:grid-cols-2">
      <Card>
        <CardHeader title="Projects" />
        {isAdmin && (
          <form className="flex gap-2 border-b p-4" onSubmit={(e) => { e.preventDefault(); run(rpc.directory.createProject({ name: project })); setProject(""); }}>
            <Input value={project} onChange={(e) => setProject(e.target.value)} placeholder="New project name" required />
            <Button type="submit" variant="outline"><Plus /> Add</Button>
          </form>
        )}
        <div className="divide-y">
          {projects.map((p) => (
            <div key={p.id} className="flex items-center gap-3 px-4 py-3">
              <div className="flex-1"><div>{p.name}</div><div className="text-[12px] text-muted-foreground">{teams.filter((t) => t.projectId === p.id).length} teams</div></div>
              {isAdmin && <Button variant="ghost" size="icon" aria-label="Delete project" onClick={() => toast.undoable(`Project ${p.name} will be deleted.`, () => rpc.directory.deleteProject({ id: p.id }).then(reloadDirectory))}><Trash2 /></Button>}
            </div>
          ))}
          {projects.length === 0 && <Empty title="No projects">Projects group teams and share settings.</Empty>}
        </div>
      </Card>
      <Card>
        <CardHeader title="Teams" />
        {isAdmin && (
          <form className="flex flex-wrap gap-2 border-b p-4" onSubmit={(e) => { e.preventDefault(); run(rpc.directory.createTeam({ name: team.name, projectId: team.projectId || undefined })); setTeam({ name: "", projectId: "" }); }}>
            <Input value={team.name} onChange={(e) => setTeam({ ...team, name: e.target.value })} placeholder="New team name" required className="flex-1" />
            <NativeSelect value={team.projectId} onChange={(e) => setTeam({ ...team, projectId: e.target.value })} className="w-44">
              <option value="">No project</option>
              {projects.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
            </NativeSelect>
            <Button type="submit" variant="outline"><Plus /> Add</Button>
          </form>
        )}
        <div className="divide-y">
          {teams.map((t) => (
            <div key={t.id} className="flex flex-wrap items-center gap-3 px-4 py-3">
              <div className="flex-1">
                <div>{t.name}</div>
                <div className="text-[12px] text-muted-foreground">Alert label: {t.alertLabel}{(t.memberGroups.length > 0 || t.ownerGroups.length > 0) && " · identity provider groups"}</div>
              </div>
              {isAdmin && <Button variant="ghost" size="sm" onClick={() => setLinking(t)}><Link2 /> Groups</Button>}
              {isAdmin ? (
                <NativeSelect value={t.projectId ?? ""} onChange={(e) => run(rpc.directory.updateTeam({ id: t.id, name: t.name, description: t.description, projectId: e.target.value }))} className="w-44" aria-label="Project">
                  <option value="">No project</option>
                  {projects.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
                </NativeSelect>
              ) : <span className="text-muted-foreground">{projects.find((p) => p.id === t.projectId)?.name}</span>}
              {isAdmin && <Button variant="ghost" size="icon" aria-label="Delete team" onClick={() => toast.undoable(`Team ${t.name} will be deleted.`, () => rpc.directory.deleteTeam({ id: t.id }).then(reloadDirectory))}><Trash2 /></Button>}
            </div>
          ))}
        </div>
      </Card>
      <Dialog open={!!linking} onOpenChange={(o) => !o && setLinking(null)}>
        {linking && <GroupLinks team={linking} onDone={() => { setLinking(null); reloadDirectory(); }} />}
      </Dialog>
    </div>
  );
}
