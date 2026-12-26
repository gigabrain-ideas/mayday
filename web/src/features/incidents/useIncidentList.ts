import { useCallback, useState } from "react";
import { Severity } from "@/gen/mayday/v1/common_pb";
import type { Incident, IncidentPage } from "@/gen/mayday/v1/incidents_pb";
import { rpc } from "@/lib/api";
import { useLive, useQuery, useSpreadReload } from "@/lib/hooks";
import { RELOAD_SPREAD } from "@/lib/live";
import { patchIncidents } from "@/lib/patch";
import { useToast } from "@/lib/toast";

export interface IncidentFilter { open: boolean; severity: Severity[]; team: string[]; q?: string }

/**
 * The incidents that match the filter, and more pages on demand. Each incident event carries the row: the list patches itself. It
 * reloads after events were lost, with more pages loaded, or with a text search. Timeline entries change no column of it.
 */
export function useIncidentList(filter: IncidentFilter) {
  const toast = useToast();
  const [extra, setExtra] = useState<Incident[]>([]);
  const [cursor, setCursor] = useState<string | undefined>();
  const load = (cursor?: string) => rpc.incidents.listIncidents({ ...filter, limit: 50, cursor });
  const { data, error, loading, reload, update } = useQuery(() => load(), [JSON.stringify(filter)]);
  const reloadLater = useSpreadReload(useCallback(() => { setExtra([]); reload(); }, [reload, setExtra]));
  useLive({ types: ["incident.created", "incident.updated"] }, (t) => t.startsWith("incident.") && t !== "incident.timeline", (e) => {
    const patch = (page: IncidentPage) => patchIncidents(page, e.item, { ...filter, teamIds: filter.team });
    // Events can arrive faster than renders: each patch builds on the previous one.
    if (e.type.startsWith("incident.") && data && !extra.length && patch(data)) update((page) => patch(page) ?? page);
    else reloadLater();
  }, RELOAD_SPREAD, true);

  const next = extra.length ? cursor : data?.nextCursor;
  const more = async () => {
    try {
      const page = await load(next);
      setExtra((e) => [...e, ...page.items]);
      setCursor(page.nextCursor);
    } catch (e) { toast.error(e); }
  };
  return { items: [...(data?.items ?? []), ...extra], error, loading: loading && !data, reload, more: next ? more : undefined, forgetMore: () => setExtra([]) };
}
