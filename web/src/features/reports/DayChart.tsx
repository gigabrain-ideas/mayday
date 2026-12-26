import { useState } from "react";
import { Severity } from "@/gen/mayday/v1/common_pb";
import type { DayRow, Report } from "@/gen/mayday/v1/reporting_pb";
import { SEVERITIES } from "@/lib/enums";

/** Severity is ordinal: one gray ramp, darkest = most severe. Red stays reserved for status. */
const fill = (s: Severity) => `var(--chart-${s})`;

const count = (d: DayRow, s: Severity) => d.bySeverity[Severity[s]] ?? 0;

export function Legend() {
  return (
    <div className="flex flex-wrap gap-3">
      {SEVERITIES.map((s) => (
        <span key={s} className="flex items-center gap-1.5 text-[11px] text-muted-foreground">
          <span className="size-2.5 rounded-sm" style={{ background: fill(s) }} />{Severity[s]}
        </span>
      ))}
    </div>
  );
}

export function DayChart({ r }: { r: Report }) {
  const [hover, setHover] = useState<number | null>(null);
  const days = r.byDay;
  const totals = days.map((d) => SEVERITIES.reduce((a, s) => a + (count(d, s)), 0));
  const max = Math.max(1, ...totals);
  const ticks = Array.from(new Set([0, Math.ceil(max / 2), max]));
  const W = 1000, H = 220, pad = { l: 28, r: 8, t: 10, b: 24 };
  const bw = (W - pad.l - pad.r) / Math.max(1, days.length);
  const y = (v: number) => pad.t + (H - pad.t - pad.b) * (1 - v / max);
  const hd = hover != null ? days[hover] : null;

  return (
    <div className="relative px-4 pb-4 pt-2">
      <svg viewBox={`0 0 ${W} ${H}`} className="h-56 w-full" role="img" aria-label="Incidents per day, stacked by severity" onMouseLeave={() => setHover(null)}>
        {ticks.map((t) => (
          <g key={t}>
            <line x1={pad.l} x2={W - pad.r} y1={y(t)} y2={y(t)} stroke="var(--border)" strokeWidth={1} />
            <text x={pad.l - 6} y={y(t) + 4} textAnchor="end" fontSize={10} fill="var(--muted-foreground)">{t}</text>
          </g>
        ))}
        {days.map((d, i) => {
          let acc = 0;
          const x = pad.l + i * bw;
          const w = Math.max(1, bw - 2);
          return (
            <g key={d.day} onMouseEnter={() => setHover(i)}>
              <rect x={x} y={pad.t} width={bw} height={H - pad.t - pad.b} fill={hover === i ? "var(--accent)" : "transparent"} />
              {[...SEVERITIES].reverse().map((s) => {
                const v = count(d, s);
                if (!v) return null;
                const y0 = y(acc), y1 = y(acc + v);
                acc += v;
                return <rect key={s} x={x + 1} y={y1 + 1} width={w} height={Math.max(0, y0 - y1 - 2)} rx={2} fill={fill(s)} />;
              })}
              {(i % Math.ceil(days.length / 10) === 0) && (
                <text x={x + bw / 2} y={H - 6} textAnchor="middle" fontSize={10} fill="var(--muted-foreground)">{d.day.slice(5)}</text>
              )}
            </g>
          );
        })}
      </svg>
      {hd && hover != null && (
        <div className="pointer-events-none absolute top-2 z-10 rounded-md border bg-card/95 px-3 py-2 text-[12px] shadow-lg backdrop-blur"
          style={{ left: `clamp(8px, calc(${((pad.l + hover * bw + bw / 2) / W) * 100}% - 80px), calc(100% - 180px))` }}>
          <div className="font-medium">{hd.day} · {totals[hover]} incidents</div>
          {SEVERITIES.filter((s) => count(hd, s)).map((s) => (
            <div key={s} className="flex items-center gap-2 text-muted-foreground"><span className="size-2 rounded-sm" style={{ background: fill(s) }} />{Severity[s]}: {count(hd, s)}</div>
          ))}
          <div className="text-muted-foreground">Alerts: {hd.alerts}</div>
        </div>
      )}
    </div>
  );
}
