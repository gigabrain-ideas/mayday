import { useState } from "react";
import { Link } from "react-router";
import { Link2, Siren } from "lucide-react";
import type { Incident } from "@/gen/mayday/v1/incidents_pb";
import { useSession } from "@/lib/session";
import { Button, Card, CardHeader, Input } from "@/components/ui";

export function AlertIncident({ incident, onLink }: { incident?: Incident; onLink: (ref: string) => void }) {
  const { canWrite } = useSession();
  const [incidentRef, setIncidentRef] = useState("");
  return (
    <Card>
      <CardHeader title="Incident" />
      <div className="p-4">
        {incident ? (
          <Link to={`/incidents/${incident.key}`} className="flex items-center gap-2 hover:underline"><Siren className="size-4" />{incident.key} · {incident.title}</Link>
        ) : canWrite ? (
          <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); onLink(incidentRef); }}>
            <Input value={incidentRef} onChange={(e) => setIncidentRef(e.target.value)} placeholder="INC-42" />
            <Button type="submit" variant="outline" disabled={!incidentRef}><Link2 /> Link</Button>
          </form>
        ) : <span className="text-muted-foreground">Not linked</span>}
      </div>
    </Card>
  );
}
