import { Mic, MicOff } from "lucide-react";
import { Button, Tip } from "@/components/ui";
import { useDictation } from "@/lib/dictation";

/** Voice input. Stylus input (for example Apple Pencil Scribble) works in every text field without extra code. */
export function DictateButton({ onText }: { onText: (t: string) => void }) {
  const d = useDictation(onText);
  if (!d.supported) return null;
  return (
    <Tip content={d.listening ? "Stop dictation" : "Dictate with your voice"}>
      <Button type="button" variant={d.listening ? "destructive" : "ghost"} size="icon" onClick={d.toggle} aria-label="Dictate">
        {d.listening ? <MicOff /> : <Mic />}
      </Button>
    </Tip>
  );
}
