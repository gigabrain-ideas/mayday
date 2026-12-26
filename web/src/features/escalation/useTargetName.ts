import { TargetKind, type EscalationTarget } from "@/gen/mayday/v1/escalation_pb";
import type { Schedule } from "@/gen/mayday/v1/oncall_pb";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";

/** Gives the function that names these targets. The schedules are undefined while they load. */
export function useTargetName(targets: EscalationTarget[], schedules: Schedule[] | undefined) {
  const { teamName } = useSession();
  const userName = useUserName(targets.filter((t) => t.kind === TargetKind.USER).map((t) => t.id));
  return (t: EscalationTarget) => {
    if (t.kind === TargetKind.USER) return userName(t.id);
    const s = schedules?.find((x) => x.id === t.id);
    if (s) return `${s.teamIds.map(teamName).join(", ")} · ${s.name}`;
    return schedules ? "Deleted schedule" : "…";
  };
}
