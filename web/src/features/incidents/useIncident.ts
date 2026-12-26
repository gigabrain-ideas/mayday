import { useEffect } from "react";
import type { Timestamp } from "@bufbuild/protobuf/wkt";
import type { Incident, IncidentPatch, Postmortem } from "@/gen/mayday/v1/incidents_pb";
import { items, rpc } from "@/lib/api";
import { useLive, useQuery } from "@/lib/hooks";
import { useToast } from "@/lib/toast";

export type Patch = Partial<Omit<IncidentPatch, "$typeName" | "$unknown">>;

/** One incident with its timeline, kept up to date, and what a person can do with it. */
export function useIncident(key: string) {
  const toast = useToast();
  const { data: incident, error, reload, setData } = useQuery(() => rpc.incidents.getIncident({ ref: key }), [key]);
  const timeline = useQuery(() => items(rpc.incidents.listTimeline({ ref: key })), [key]);
  useLive({ subject: incident?.id }, (t, id) => t.startsWith("incident.") && id === incident?.id, () => { reload(); timeline.reload(); });

  const loaded = !!incident;
  useEffect(() => { if (error && loaded) toast.error(error); }, [error, loaded, toast]);

  /** True when the call succeeded. The text says what was saved. */
  const save = async (call: Promise<Incident>, text: string) => {
    try { setData(await call); toast.show(text, "success"); return true; } catch (e) { toast.error(e); return false; }
  };
  const actions = {
    patch: async (body: Patch) => {
      try {
        setData(await rpc.incidents.updateIncident({ ref: key, patch: { ...body, version: incident?.version } }));
        timeline.reload();
      } catch (e) {
        toast.error(e);
        reload();
      }
    },
    addEntry: async (text: string, at?: Timestamp) => {
      try {
        await rpc.incidents.addTimelineEntry({ ref: key, text, at });
        timeline.reload();
        return true;
      } catch (e) { toast.error(e); return false; }
    },
    saveResolution: (notes: string) => save(rpc.incidents.saveResolution({ ref: key, notes }), "Resolution saved."),
    savePostmortem: (postmortem: Postmortem) => save(rpc.incidents.savePostmortem({ ref: key, postmortem }), "Postmortem saved."),
  };
  return { incident, error, reload, timeline: timeline.data, actions };
}
