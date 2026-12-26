import { useState } from "react";
import { Send } from "lucide-react";
import type { Alert } from "@/gen/mayday/v1/alerting_pb";
import type { ActivityEntry } from "@/gen/mayday/v1/history_pb";
import { EntryKind } from "@/gen/mayday/v1/incidents_pb";
import { enumLabel } from "@/lib/enums";
import { useSession } from "@/lib/session";
import { ago } from "@/lib/utils";
import { Button, Card, CardHeader, Textarea } from "@/components/ui";
import { ActorIcon, ActorName } from "@/components/actor";
import { DictateButton } from "@/components/DictateButton";

export function AlertHistory({ alert: a, entries, onNote }: { alert: Alert; entries?: ActivityEntry[]; onNote: (text: string) => Promise<boolean> }) {
  const { canWrite } = useSession();
  const [text, setText] = useState("");
  return (
    <Card>
      <CardHeader title="History" />
      {a.description && <p className="whitespace-pre-wrap border-b px-5 py-4 text-muted-foreground">{a.description}</p>}
      {canWrite && (
        <form className="flex gap-2 border-b p-4" onSubmit={(e) => { e.preventDefault(); if (text.trim()) onNote(text).then((ok) => ok && setText("")); }}>
          <Textarea value={text} onChange={(e) => setText(e.target.value)} placeholder="Add a note" className="min-h-14" />
          <DictateButton onText={(t) => setText((p) => (p ? p + " " : "") + t)} />
          <Button type="submit" size="icon" aria-label="Post"><Send /></Button>
        </form>
      )}
      <ol className="divide-y">
        {[...(entries ?? [])].reverse().map((u) => (
          <li key={u.id} className="flex gap-3 px-5 py-3">
            <ActorIcon actor={u.actor} className="mt-0.5 size-4" />
            <div className="flex-1">
              <div className="flex text-[12px]"><span className="font-medium"><ActorName actor={u.actor} /></span><span className="ml-2 text-muted-foreground">{enumLabel(EntryKind, u.kind)}</span><span className="ml-auto text-muted-foreground">{ago(u.at)}</span></div>
              <p className="whitespace-pre-wrap">{u.text}</p>
            </div>
          </li>
        ))}
        {entries?.length === 0 && <li className="px-5 py-6 text-center text-muted-foreground">No history yet.</li>}
      </ol>
    </Card>
  );
}
