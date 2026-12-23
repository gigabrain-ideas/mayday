import { AlertStatus, type AlertPage } from "@/gen/mayday/v1/alerting_pb";
import type { Severity } from "@/gen/mayday/v1/common_pb";
import { rpc } from "@/lib/api";
import { useLive, useQuery, useSpreadReload } from "@/lib/hooks";
import { RELOAD_SPREAD } from "@/lib/live";
import { patchAlerts } from "@/lib/patch";

/**
 * The alerts that match the filters. Each alert event carries the row: the list patches itself. It reloads after events were lost or
 * for an event without a row. Escalation events (alert.paged, alert.page_failed, alert.escalation_exhausted) change no column of it.
 */
export function useAlertList(status: AlertStatus[], severity: Severity[], team: string[]) {
  const { data, error, loading, reload, update } = useQuery(() => rpc.alerts.listAlerts({ status, severity, team, limit: 100 }), [status.join(), severity.join(), team.join()]);
  const reloadLater = useSpreadReload(reload);
  useLive({ types: ["alert.created", "alert.updated"] }, (t) => t === "alert.created" || t === "alert.updated", (e) => {
    const patch = (page: AlertPage) => patchAlerts(page, e.item, { status, severity, teamIds: team });
    // Events can arrive faster than renders: each patch builds on the previous one.
    if (e.type.startsWith("alert.") && data && patch(data)) update((page) => patch(page) ?? page);
    else reloadLater();
  }, RELOAD_SPREAD, true);
  return { data, error, loading, reload };
}
