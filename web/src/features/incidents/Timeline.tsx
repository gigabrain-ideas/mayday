import { useState } from "react";
import { Send } from "lucide-react";
import type { Timestamp } from "@bufbuild/protobuf/wkt";
import { ActorKind } from "@/gen/mayday/v1/common_pb";
import { EntryKind, type Incident, type TimelineEntry } from "@/gen/mayday/v1/incidents_pb";
import { useSession } from "@/lib/session";
import { ago, cn, dateTime, fromLocalInput, time } from "@/lib/utils";
import { Markdown } from "@/lib/markdown";
import { Button, Input, Spinner, Textarea } from "@/components/ui";
import { ActorIcon, ActorName } from "@/components/actor";
import { DictateButton } from "@/components/DictateButton";

export function Timeline({ inc, entries, onAdd }: { inc: Incident; entries?: TimelineEntry[]; onAdd: (text: string, at?: Timestamp) => Promise<boolean> }) {
  const { canWrite } = useSession();
  const [text, setText] = useState("");
  const [at, setAt] = useState("");
  const add = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!text.trim()) return;
    if (await onAdd(text, fromLocalInput(at))) { setText(""); setAt(""); }
  };
  return (
    <div>
      {inc.description && <div className="border-b px-5 py-4 whitespace-pre-wrap text-muted-foreground">{inc.description}</div>}
      {canWrite && (
        <form onSubmit={add} className="flex flex-col gap-2 border-b p-4">
          <div className="flex gap-2">
            <Textarea value={text} onChange={(e) => setText(e.target.value)} placeholder="Add an update. Write, use a stylus, or dictate." className="min-h-16"
              onKeyDown={(e) => { if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) add(e); }} />
            <DictateButton onText={(t) => setText((p) => (p ? p + " " : "") + t)} />
          </div>
          <div className="flex items-center justify-end gap-2">
            <Input type="datetime-local" value={at} onChange={(e) => setAt(e.target.value)} className="w-56" aria-label="Event time (optional)" title="Event time (optional)" />
            <Button type="submit" size="sm" disabled={!text.trim()}><Send /> Post</Button>
          </div>
        </form>
      )}
      {!entries ? <div className="flex justify-center p-8"><Spinner /></div> : (
        <ol className="relative px-5 py-4">
          {[...entries].reverse().map((e) => (
            <li key={e.id} className="relative flex gap-3 pb-5 last:pb-0">
              <div className={cn("relative z-10 flex size-7 shrink-0 items-center justify-center rounded-full border bg-card",
                e.actor?.kind === ActorKind.AGENT && "border-foreground", e.kind === EntryKind.ALERT && "border-destructive/50 text-destructive")}>
                <ActorIcon actor={e.actor} className="size-3.5" />
              </div>
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-baseline gap-x-2 text-[12px]">
                  <span className="font-medium"><ActorName actor={e.actor} /></span>
                  <span className="eyebrow">{EntryKind[e.kind].toLowerCase()}</span>
                  <span className="ml-auto text-muted-foreground" title={dateTime(e.at)}>{time(e.at)} · {ago(e.at)}</span>
                </div>
                <div className="mt-1">{e.actor?.kind === ActorKind.AGENT && e.text.includes("\n") ? <Markdown text={e.text} /> : <p className="whitespace-pre-wrap">{e.text}</p>}</div>
              </div>
            </li>
          ))}
        </ol>
      )}
    </div>
  );
}
