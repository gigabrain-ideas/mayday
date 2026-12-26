import { timestampFromDate, timestampMs, type Timestamp } from "@bufbuild/protobuf/wkt";
import type { TeamMember } from "@/gen/mayday/v1/directory_pb";
import { PeriodUnit, type ScheduleRotation } from "@/gen/mayday/v1/oncall_pb";
import { dateTime } from "@/lib/utils";

export const DAY = 86_400_000;
export const UNITS = [PeriodUnit.HOURS, PeriodUnit.DAYS, PeriodUnit.WEEKS];
export const unitName = (u: PeriodUnit) => PeriodUnit[u].toLowerCase();
export const ms = (t: Timestamp | undefined) => (t ? timestampMs(t) : 0);
export const inDays = (days: number, now = Date.now()) => timestampFromDate(new Date(now + days * DAY));

function every(r: ScheduleRotation) {
  const unit = unitName(r.periodUnit);
  return r.periodLength === 1 ? `every ${unit.slice(0, -1)}` : `every ${r.periodLength} ${unit}`;
}

export function describe(r: ScheduleRotation, i: number) {
  const hours = r.windows.length ? r.windows.map((w) => `${w.start}–${w.end}`).join(", ") : "all day";
  return `${r.name || `Rotation ${i + 1}`}: hands off ${every(r)} from ${dateTime(r.startsAt)}, ${hours}`;
}

/** Only people cover a schedule. */
export const canCover = (m: TeamMember) => !m.agent && !m.disabled;
