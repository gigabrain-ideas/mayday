import { useEffect, useState } from "react";
import { Link } from "react-router";
import { Bell } from "lucide-react";
import type { Alert } from "@/gen/mayday/v1/alerting_pb";
import type { Incident } from "@/gen/mayday/v1/incidents_pb";
import { rpc } from "@/lib/api";
import { Card, CardHeader } from "@/components/ui";
import { AlertStatusBadge } from "@/components/badges";

export function LinkedAlerts({ inc }: { inc: Incident }) {
  const [alerts, setAlerts] = useState<Alert[]>([]);
  useEffect(() => {
    let overtaken = false;
    Promise.all(inc.alertIds.slice(0, 20).map((id) => rpc.alerts.getAlert({ id }).catch(() => null))).then((a) => { if (!overtaken) setAlerts(a.filter(Boolean) as Alert[]); });
    return () => { overtaken = true; };
  }, [inc.alertIds]);
  if (inc.alertIds.length === 0) return null;
  return (
    <Card>
      <CardHeader title="Alerts" />
      <div className="divide-y">
        {alerts.map((a) => (
          <Link key={a.id} to={`/alerts/${a.id}`} className="flex items-start gap-3 px-4 py-3 hover:bg-accent/60">
            <Bell className="mt-0.5 size-4 shrink-0" />
            <div className="min-w-0 flex-1">
              <div className="line-clamp-2">{a.title}</div>
              <div className="mt-1 flex items-center gap-2 text-[12px] text-muted-foreground"><AlertStatusBadge status={a.status} /> ×{String(a.count)} · {a.source}</div>
            </div>
          </Link>
        ))}
      </div>
    </Card>
  );
}
