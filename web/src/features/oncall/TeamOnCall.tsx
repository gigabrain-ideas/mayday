import { useState } from "react";
import type { Team } from "@/gen/mayday/v1/directory_pb";
import { items, rpc } from "@/lib/api";
import { useLiveQuery } from "@/lib/hooks";
import { EscalationPolicies } from "@/features/escalation/EscalationPolicies";
import { TeamRunbooks } from "@/features/runbooks/TeamRunbooks";
import { Schedules } from "@/features/oncall/Schedules";
import { Overrides } from "@/features/oncall/Overrides";
import { Members } from "@/features/oncall/Members";

/** The schedules, overrides, escalation policies, runbooks and members of one team. The cards share one load of members and schedules. */
export function TeamOnCall({ team }: { team: Team }) {
  const all = useLiveQuery(() => items(rpc.oncall.listSchedules({})), [], ["oncall.changed"]);
  const members = useLiveQuery(() => items(rpc.directory.listTeamMembers({ id: team.id })), [team.id], ["oncall.changed"]);
  const [picked, setPicked] = useState<string | null>(null);
  const own = all.data?.filter((s) => s.teamIds.includes(team.id));
  const schedule = own?.find((s) => s.id === picked) ?? own?.[0];
  return (
    <div className="grid gap-5 xl:grid-cols-[1fr_360px]">
      <div className="space-y-5">
        <Schedules team={team} members={members.data ?? []} schedules={own} shown={schedule} onPick={setPicked} onSaved={all.reload} />
        {schedule && <Overrides schedule={schedule} members={members.data ?? []} />}
        <EscalationPolicies team={team} members={members.data ?? []} schedules={all.data} />
        <TeamRunbooks team={team} />
      </div>
      <Members team={team} members={members.data} onChange={members.reload} />
    </div>
  );
}
