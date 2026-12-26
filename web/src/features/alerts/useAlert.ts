import { useEffect } from "react";
import type { Alert } from "@/gen/mayday/v1/alerting_pb";
import { SubjectType } from "@/gen/mayday/v1/history_pb";
import { EntryKind } from "@/gen/mayday/v1/incidents_pb";
import { items, rpc } from "@/lib/api";
import { useLive, useQuery } from "@/lib/hooks";
import { useToast } from "@/lib/toast";

/** One alert with its incident and its history, kept up to date, and what a person can do with it. */
export function useAlert(id: string) {
  const toast = useToast();
  const { data: alert, error, reload, setData } = useQuery(() => rpc.alerts.getAlert({ id }), [id]);
  const incident = useQuery(alert?.incidentId ? () => rpc.incidents.getIncident({ ref: alert.incidentId! }) : null, [alert?.incidentId]);
  const history = useQuery(() => items(rpc.history.listActivity({ type: SubjectType.ALERT, id })), [id]);
  useLive({ subject: id }, (t, sid) => (t === "alert.updated" || t === "alert.history") && sid === id, () => { reload(); history.reload(); });

  const loaded = !!alert;
  useEffect(() => { if (error && loaded) toast.error(error); }, [error, loaded, toast]);

  /** True when the call succeeded. */
  const act = async (call: Promise<Alert>) => {
    try { setData(await call); history.reload(); return true; } catch (e) { toast.error(e); return false; }
  };
  const actions = {
    acknowledge: () => act(rpc.alerts.acknowledgeAlert({ id })),
    resolve: () => act(rpc.alerts.resolveAlert({ id })),
    addNote: (text: string) => act(rpc.alerts.addAlertUpdate({ id, text })),
    link: (ref: string) => act(rpc.alerts.linkAlert({ id, incident: ref })),
    openRunbook: () => {
      const url = alert?.runbookUrl ?? "";
      rpc.history.reportActivity({ subject: { type: SubjectType.ALERT, id }, kind: EntryKind.RUNBOOK_OPENED, text: `Opened the runbook ${url}`, data: { url } }).then(history.reload, () => undefined);
    },
  };
  return { alert, error, reload, incident: incident.data, history: history.data, actions };
}
