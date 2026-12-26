import { Copy, ExternalLink } from "lucide-react";
import { Tip } from "@/components/ui";
import { useSession } from "@/lib/session";
import { useToast } from "@/lib/toast";

/** Link to the trace of a run in the tracing UI, or undefined when tracing or the link template is not configured. */
function traceUrl(template: string, traceId: string): string | undefined {
  return template ? template.split("{traceId}").join(encodeURIComponent(traceId)) : undefined;
}

/** Link to the OpenTelemetry trace of an agent run. Without MAYDAY_TRACE_URL_TEMPLATE the trace ID is shown for copying. */
export function RunTrace({ traceId }: { traceId?: string }) {
  const { me } = useSession();
  const toast = useToast();
  if (!traceId) return null;
  const url = traceUrl(me.traceUrlTemplate, traceId);
  if (url) {
    return (
      <a href={url} target="_blank" rel="noreferrer" className="inline-flex items-center gap-1 text-[12px] hover:underline">
        <ExternalLink className="size-3.5" /> View trace
      </a>
    );
  }
  return (
    <Tip content="Copy the trace ID">
      <button type="button" onClick={() => navigator.clipboard?.writeText(traceId).then(() => toast.show("Trace ID copied."))}
        className="inline-flex items-center gap-1 font-mono text-[12px] text-muted-foreground hover:text-foreground">
        <Copy className="size-3.5" /> {traceId}
      </button>
    </Tip>
  );
}
