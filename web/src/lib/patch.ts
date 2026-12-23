import { create } from "@bufbuild/protobuf";
import { timestampFromDate, timestampMs, type Timestamp } from "@bufbuild/protobuf/wkt";
import { AlertSchema, AlertStatus, type Alert, type AlertPage } from "@/gen/mayday/v1/alerting_pb";
import { Severity } from "@/gen/mayday/v1/common_pb";
import { IncidentSchema, IncidentStatus, type Incident, type IncidentPage } from "@/gen/mayday/v1/incidents_pb";

/**
 * Live list patches. An alert or incident event carries the changed row as the list shows it (`item`); the list puts it in place by
 * its own filter and order instead of loading the page again. Each function returns the new page, or null when the page must reload
 * (no item, or a filter the client cannot check, such as a text search).
 */

type Item = Record<string, string>;
const at = (v: string | undefined) => (v ? timestampFromDate(new Date(v)) : undefined);
const ms = (t: Timestamp | undefined) => (t ? timestampMs(t) : 0);
const ids = (v: string | undefined) => (v ? v.split(",") : []);

/** Inserts, replaces or removes [row] in the items of [page], ordered by [before]. A new row after the last one belongs to a later page. */
function place<T extends { id: string }, P extends { items: T[]; nextCursor?: string }>(page: P, row: T | null, id: string, before: (a: T, b: T) => boolean): P {
  const items = page.items.filter((x) => x.id !== id);
  if (row) {
    const index = items.findIndex((x) => before(row, x));
    if (index >= 0) items.splice(index, 0, row);
    else if (!page.nextCursor) items.push(row);
  }
  return { ...page, items };
}

export interface AlertListFilter { status: AlertStatus[]; severity: Severity[]; teamIds: string[] }

export function patchAlerts(page: AlertPage, item: Item | undefined, f: AlertListFilter): AlertPage | null {
  if (!item?.id) return null;
  const row: Alert = {
    ...(page.items.find((a) => a.id === item.id) ?? create(AlertSchema)),
    id: item.id, title: item.title, severity: Severity[item.severity as keyof typeof Severity], status: AlertStatus[item.status as keyof typeof AlertStatus],
    teamIds: ids(item.teamIds), source: item.source, count: BigInt(item.count), firstSeenAt: at(item.firstSeenAt), lastSeenAt: at(item.lastSeenAt),
    incidentId: item.incidentId,
  };
  const matches = (!f.status.length || f.status.includes(row.status)) && (!f.severity.length || f.severity.includes(row.severity))
    && (!f.teamIds.length || row.teamIds.some((t) => f.teamIds.includes(t)));
  return place(page, matches ? row : null, row.id, (a, b) => ms(a.firstSeenAt) > ms(b.firstSeenAt) || (ms(a.firstSeenAt) === ms(b.firstSeenAt) && a.id > b.id));
}

export interface IncidentListFilter { open: boolean; severity: Severity[]; teamIds: string[]; q?: string }

export function patchIncidents(page: IncidentPage, item: Item | undefined, f: IncidentListFilter): IncidentPage | null {
  if (!item?.id || !item.open || f.q) return null;
  const row: Incident = {
    ...(page.items.find((i) => i.id === item.id) ?? create(IncidentSchema)),
    id: item.id, key: item.key, number: BigInt(item.number), title: item.title, severity: Severity[item.severity as keyof typeof Severity],
    status: IncidentStatus[item.status as keyof typeof IncidentStatus], teamIds: ids(item.teamIds), commanderId: item.commanderId,
    reportedAt: at(item.reportedAt), impactStartedAt: at(item.impactStartedAt), resolvedAt: at(item.resolvedAt),
  };
  const matches = (!f.open || item.open === "true") && (!f.severity.length || f.severity.includes(row.severity))
    && (!f.teamIds.length || row.teamIds.some((t) => f.teamIds.includes(t)));
  return place(page, matches ? row : null, row.id, (a, b) => a.number > b.number);
}
