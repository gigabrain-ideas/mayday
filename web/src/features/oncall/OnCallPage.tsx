import { useSearchParams } from "react-router";
import { CalendarClock } from "lucide-react";
import { items, rpc } from "@/lib/api";
import { useLiveQuery } from "@/lib/hooks";
import { useSession } from "@/lib/session";
import { PageHeader } from "@/components/PageHeader";
import { Card, Empty, NativeSelect, Spinner } from "@/components/ui";
import { NowCard } from "@/features/oncall/NowCard";
import { TeamOnCall } from "@/features/oncall/TeamOnCall";

export function OnCallPage() {
  const { teams, teamName } = useSession();
  const [params, setParams] = useSearchParams();
  const ref = params.get("team") ?? "";
  const team = teams.find((t) => t.id === ref);
  const teamId = team?.id ?? "";
  const setTeamId = (id: string) => setParams(id ? { team: id } : {}, { replace: true });
  const now = useLiveQuery(() => items(rpc.oncall.getOnCall({ teamIds: teamId ? [teamId] : [] })), [teamId], ["oncall.changed"]);
  return (
    <>
      <PageHeader title="On-call" eyebrow="Who responds now"
        actions={
          <NativeSelect value={teamId} onChange={(e) => setTeamId(e.target.value)} className="w-52" aria-label="Team">
            <option value="">All teams</option>
            {teams.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}
          </NativeSelect>
        } />
      <section className="mb-6 grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
        {!now.data ? <div className="col-span-full flex justify-center p-8"><Spinner /></div>
          : now.data.length === 0 ? <Card className="col-span-full"><Empty icon={<CalendarClock />} title="No schedules">{team ? "Team owners create schedules for their team." : "Select a team to create its first schedule."}</Empty></Card>
          : now.data.map((c) => <NowCard key={c.scheduleId} entry={c} team={c.teamIds.map(teamName).join(", ")} />)}
      </section>
      {team ? (
        <TeamOnCall key={team.id} team={team} />
      ) : <p className="text-[12px] text-muted-foreground">Select a team to see its schedules, overrides, escalation policies and members.</p>}
    </>
  );
}
