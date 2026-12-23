import type { OnCall } from "@/gen/mayday/v1/oncall_pb";
import { useUserName } from "@/lib/people";
import { dateTime } from "@/lib/utils";
import { Badge, Card } from "@/components/ui";

export function NowCard({ entry, team }: { entry: OnCall; team: string }) {
  const userName = useUserName([entry.userId]);
  return (
    <Card className="p-4">
      <div className="eyebrow">{team} · {entry.scheduleName}</div>
      {entry.userId ? (
        <>
          <div className="mt-2 text-[18px] font-light">{userName(entry.userId)}</div>
          <div className="mt-1 flex flex-wrap items-center gap-2 text-[12px] text-muted-foreground">
            {entry.until && <span>until {dateTime(entry.until)}</span>}
            {entry.overrideId && <Badge tone="outline">Override</Badge>}
          </div>
        </>
      ) : <div className="mt-2"><Badge tone="critical">Nobody on call</Badge></div>}
    </Card>
  );
}
