import { CircleAlert } from "lucide-react";
import { errorText } from "@/lib/api";
import { Button } from "@/components/ui";

/** A load that failed. Never show an empty list in its place: the data is unknown, not empty. */
export function LoadFailed({ what, error, onRetry }: { what: string; error?: Error; onRetry: () => void }) {
  return (
    <div className="flex flex-col items-center gap-2 px-6 py-10 text-center" role="alert">
      <CircleAlert className="size-6 text-destructive" />
      <div className="font-medium">Mayday could not load the {what}</div>
      <p className="max-w-md text-[12px] text-muted-foreground">{(error && errorText(error)) || "The server did not answer."} Mayday tries again when the connection is back.</p>
      <Button size="sm" variant="outline" onClick={onRetry}>Try again</Button>
    </div>
  );
}
