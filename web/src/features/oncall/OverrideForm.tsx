import { useState } from "react";
import { timestampNow } from "@bufbuild/protobuf/wkt";
import type { TeamMember } from "@/gen/mayday/v1/directory_pb";
import type { Schedule } from "@/gen/mayday/v1/oncall_pb";
import { rpc } from "@/lib/api";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";
import { fromLocalInput, toLocalInput } from "@/lib/utils";
import { Button, DialogContent, Field, Input, NativeSelect } from "@/components/ui";
import { inDays, canCover } from "@/features/oncall/schedule";

export function OverrideForm({ schedule, members, onDone }: { schedule: Schedule; members: TeamMember[]; onDone: () => void }) {
  const { user } = useSession();
  const toast = useToast();
  const anyone = schedule.canCoverOthers;
  const listed = members.filter((m) => canCover(m) && (anyone || m.userId === user.id));
  // On a shared schedule the caller can be a member of another team than the open one.
  const addSelf = schedule.canCoverSelf && !listed.some((m) => m.userId === user.id);
  const choices = addSelf ? [{ userId: user.id, name: user.name }, ...listed] : listed;
  const [f, setF] = useState(() => ({
    userId: (choices.find((m) => m.userId === user.id) ?? choices[0])?.userId ?? "",
    startsAt: toLocalInput(timestampNow()),
    endsAt: toLocalInput(inDays(1)),
    reason: "",
  }));
  return (
    <DialogContent title={`Override ${schedule.name}`} description={anyone ? "Put any team member on call for a set period." : "Put yourself on call for a set period."}>
      <form className="space-y-4" onSubmit={async (e) => {
        e.preventDefault();
        try {
          await rpc.oncall.createOverride({ scheduleId: schedule.id, userId: f.userId, startsAt: fromLocalInput(f.startsAt), endsAt: fromLocalInput(f.endsAt), reason: f.reason });
          onDone();
        } catch (err) { toast.error(err); }
      }}>
        <Field label="Who covers">
          <NativeSelect value={f.userId} onChange={(e) => setF({ ...f, userId: e.target.value })} disabled={!anyone}>
            {choices.map((m) => <option key={m.userId} value={m.userId}>{m.name}</option>)}
          </NativeSelect>
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label="From"><Input type="datetime-local" value={f.startsAt} onChange={(e) => setF({ ...f, startsAt: e.target.value })} required /></Field>
          <Field label="Until"><Input type="datetime-local" value={f.endsAt} onChange={(e) => setF({ ...f, endsAt: e.target.value })} required /></Field>
        </div>
        <Field label="Reason"><Input value={f.reason} onChange={(e) => setF({ ...f, reason: e.target.value })} placeholder="Ana is sick" /></Field>
        <Button type="submit" className="w-full" disabled={!f.userId}>Add override</Button>
      </form>
    </DialogContent>
  );
}
