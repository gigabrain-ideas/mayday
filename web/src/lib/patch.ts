import { OPEN_STATUSES, type Alert, type AlertStatus, type Incident, type IncidentStatus, type Page, type Severity } from "./api";

/**
 * Live list patches. An alert or incident event carries the changed row as the list shows it (`item`); the list puts it in place by
 * its own filter and order instead of loading the page again. Each function returns the new page, or null when the page must reload
 * (no item, or a filter the client cannot check, such as a text search).
 */

const iso = (v: string | undefined) => (v ? new Date(v).toISOString() : undefined);

/** Inserts, replaces or removes [row] in [items], ordered by [before]. A new row after the last one belongs to a later page. */
function place<T extends { id: string }>(page: Page<T>, row: T | null, id: string, before: (a: T, b: T) => boolean): Page<T> {
  const items = page.items.filter((x) => x.id !== id);
  if (row) {
    const at = items.findIndex((x) => before(row, x));
    if (at >= 0) items.splice(at, 0, row);
    else if (!page.nextCursor) items.push(row);
  }
  return { ...page, items };
}

export interface AlertListFilter { status: AlertStatus[]; severity: Severity[]; teamIds: string[] }

export function patchAlerts(page: Page<Alert>, item: Record<string, string> | undefined, f: AlertListFilter): Page<Alert> | null {
  if (!item?.id) return null;
  const old = page.items.find((a) => a.id === item.id);
  const row: Alert = {
    ...(old ?? { fingerprint: "", description: "", labels: {}, updates: [], version: 0 }),
    id: item.id, title: item.title, severity: item.severity as Severity, status: item.status as AlertStatus, teamIds: item.teamIds ? item.teamIds.split(",") : [],
    source: item.source, count: Number(item.count), firstSeenAt: iso(item.firstSeenAt)!, lastSeenAt: iso(item.lastSeenAt)!, incidentId: item.incidentId,
  };
  const matches = (!f.status.length || f.status.includes(row.status)) && (!f.severity.length || f.severity.includes(row.severity))
    && (!f.teamIds.length || row.teamIds.some((t) => f.teamIds.includes(t)));
  return place(page, matches ? row : null, row.id, (a, b) => a.firstSeenAt > b.firstSeenAt || (a.firstSeenAt === b.firstSeenAt && a.id > b.id));
}

export interface IncidentListFilter { open: boolean; severity: Severity[]; teamIds: string[]; q?: string }

export function patchIncidents(page: Page<Incident>, item: Record<string, string> | undefined, f: IncidentListFilter): Page<Incident> | null {
  if (!item?.id || f.q) return null;
  const old = page.items.find((i) => i.id === item.id);
  const row: Incident = {
    ...(old ?? { description: "", postmortemRequired: false, resolutionNotes: "", alertIds: [], labels: {}, version: 0 } as unknown as Incident),
    id: item.id, key: item.key, number: Number(item.number), title: item.title, severity: item.severity as Severity,
    status: item.status as IncidentStatus, teamIds: item.teamIds ? item.teamIds.split(",") : [], commanderId: item.commanderId,
    reportedAt: iso(item.reportedAt)!, impactStartedAt: iso(item.impactStartedAt), resolvedAt: iso(item.resolvedAt),
  };
  const matches = (!f.open || OPEN_STATUSES.includes(row.status)) && (!f.severity.length || f.severity.includes(row.severity))
    && (!f.teamIds.length || row.teamIds.some((t) => f.teamIds.includes(t)));
  return place(page, matches ? row : null, row.id, (a, b) => a.number > b.number);
}
