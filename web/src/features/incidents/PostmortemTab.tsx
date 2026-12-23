import { useState } from "react";
import { FileText, Plus, Trash2 } from "lucide-react";
import { create } from "@bufbuild/protobuf";
import { AgentAction, SubjectKind } from "@/gen/mayday/v1/agents_pb";
import { ActionItemSchema, PostmortemSchema, PostmortemStatus, type ActionItem, type Incident, type Postmortem } from "@/gen/mayday/v1/incidents_pb";
import { enumLabel } from "@/lib/enums";
import { useUserName } from "@/lib/people";
import { useSession } from "@/lib/session";
import { cn, dateTime } from "@/lib/utils";
import { Badge, Button, Field, Input, EnumSelect, Textarea } from "@/components/ui";
import { DictateButton } from "@/components/DictateButton";
import { AgentTriggerDialog } from "@/features/agent-runs/AgentTriggerDialog";
import { useAgentTrigger } from "@/features/agent-runs/useAgentTrigger";

type PostmortemText = "summary" | "impact" | "rootCause" | "detection" | "resolution" | "lessons";

const PM_FIELDS: [PostmortemText, string, string][] = [
  ["summary", "Summary", "What happened, in two or three sentences."],
  ["impact", "Impact", "Who was affected, how long, how much."],
  ["rootCause", "Root cause", "The cause and the contributing factors."],
  ["detection", "Detection", "How we found out. Could we have found out sooner?"],
  ["resolution", "Resolution", "What stopped the impact."],
  ["lessons", "Lessons", "What went well, what went wrong, where we were lucky."],
];

const EMPTY = create(PostmortemSchema, { status: PostmortemStatus.DRAFT });
const POSTMORTEM_STATUSES = [PostmortemStatus.DRAFT, PostmortemStatus.IN_REVIEW, PostmortemStatus.PUBLISHED];

export function PostmortemTab({ inc, onSave }: { inc: Incident; onSave: (postmortem: Postmortem) => Promise<boolean> }) {
  const { canWrite } = useSession();
  const userName = useUserName([inc.postmortem?.updatedBy?.onBehalfOf]);
  const [draft, setDraft] = useState<Postmortem>();
  const pm = draft ?? inc.postmortem ?? EMPTY;
  const dirty = draft !== undefined;
  const trigger = useAgentTrigger({ kind: SubjectKind.INCIDENT, ref: inc.key });
  const set = (p: Partial<Postmortem>) => setDraft((d) => ({ ...(d ?? pm), ...p }));
  const save = async () => {
    if (await onSave(pm)) setDraft((d) => (d === pm ? undefined : d));
  };
  const items = pm.actionItems;
  const setItem = (i: number, v: Partial<ActionItem>) => set({ actionItems: items.map((x, j) => (j === i ? { ...x, ...v } : x)) });

  return (
    <div className="space-y-4 p-5">
      <div className="flex flex-wrap items-center gap-2">
        {inc.postmortemRequired ? <Badge tone="warning">Required by policy</Badge> : <Badge tone="outline">Optional</Badge>}
        {inc.postmortemDueAt && <span className="text-[12px] text-muted-foreground">Due {dateTime(inc.postmortemDueAt)}</span>}
        {pm.updatedBy && <span className="text-[12px] text-muted-foreground">Last change by {pm.updatedBy.name}{pm.updatedBy.onBehalfOf ? ` for ${userName(pm.updatedBy.onBehalfOf)}` : ""}</span>}
        {canWrite && <Button variant="outline" size="sm" className="ml-auto" onClick={() => trigger.open(AgentAction.POSTMORTEM)}><FileText /> Draft with agent</Button>}
      </div>
      {PM_FIELDS.map(([k, label, hint]) => (
        <Field key={k} label={label}>
          <div className="flex gap-2">
            <Textarea value={pm[k]} onChange={(e) => set({ [k]: e.target.value })} placeholder={hint} disabled={!canWrite} className="min-h-20" />
            {canWrite && <DictateButton onText={(t) => set({ [k]: (pm[k] ? pm[k] + " " : "") + t })} />}
          </div>
        </Field>
      ))}
      <Field group label="Action items">
        <div className="space-y-2">
          {items.map((it, i) => (
            <div key={i} className="flex items-center gap-2">
              <input type="checkbox" checked={it.done} onChange={(e) => setItem(i, { done: e.target.checked })} disabled={!canWrite} className="size-4 accent-current" aria-label="Done" />
              <Input value={it.text} onChange={(e) => setItem(i, { text: e.target.value })} disabled={!canWrite} className={cn(it.done && "line-through text-muted-foreground")} />
              <Input value={it.owner} onChange={(e) => setItem(i, { owner: e.target.value })} placeholder="Owner" disabled={!canWrite} className="w-40" />
              {canWrite && <Button variant="ghost" size="icon" onClick={() => set({ actionItems: items.filter((_, j) => j !== i) })} aria-label="Remove"><Trash2 /></Button>}
            </div>
          ))}
          {canWrite && <Button variant="ghost" size="sm" onClick={() => set({ actionItems: [...items, create(ActionItemSchema)] })}><Plus /> Add action item</Button>}
        </div>
      </Field>
      {canWrite && (
        <div className="flex items-center justify-end gap-2 border-t pt-4">
          <EnumSelect type={PostmortemStatus} options={POSTMORTEM_STATUSES.map((s) => [s, enumLabel(PostmortemStatus, s)])} value={pm.status} onChange={(status) => set({ status })} className="w-40" aria-label="Postmortem status" />
          <Button onClick={save} disabled={!dirty}>Save postmortem</Button>
        </div>
      )}
      <AgentTriggerDialog trigger={trigger} />
    </div>
  );
}
