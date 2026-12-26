import { create } from "@bufbuild/protobuf";
import { Code, ConnectError, createClient, type Interceptor } from "@connectrpc/connect";
import { createGrpcWebTransport } from "@connectrpc/connect-web";
import { AgentRunService, AgentService } from "@/gen/mayday/v1/agents_pb";
import { AlertService } from "@/gen/mayday/v1/alerting_pb";
import { AuditService } from "@/gen/mayday/v1/audit_pb";
import { DirectoryService } from "@/gen/mayday/v1/directory_pb";
import { EscalationService } from "@/gen/mayday/v1/escalation_pb";
import { EventSchema, EventService, type Event as LiveEvent } from "@/gen/mayday/v1/events_pb";
import { HistoryService } from "@/gen/mayday/v1/history_pb";
import { AuthService, UserService } from "@/gen/mayday/v1/identity_pb";
import { IncidentService } from "@/gen/mayday/v1/incidents_pb";
import { OnCallService } from "@/gen/mayday/v1/oncall_pb";
import { PolicyService } from "@/gen/mayday/v1/policy_pb";
import { ReportService } from "@/gen/mayday/v1/reporting_pb";
import { RunbookService } from "@/gen/mayday/v1/runbooks_pb";
import { accessToken } from "@/lib/oidc";
import { tracedFetch } from "@/lib/telemetry";

/** Tells the application that the session ended, so it shows the sign-in page. */
export const signedOut = () => window.dispatchEvent(new Event("mayday:unauthenticated"));

const authenticate: Interceptor = (next) => async (req) => {
  const token = await accessToken();
  if (token) req.header.set("Authorization", `Bearer ${token}`);
  try {
    return await next(req);
  } catch (e) {
    if (ConnectError.from(e).code === Code.Unauthenticated) signedOut();
    throw e;
  }
};

const transport = createGrpcWebTransport({
  baseUrl: window.location.origin,
  fetch: (input, init) => tracedFetch(input, init),
  interceptors: [authenticate],
});

/** The typed gRPC-Web clients of the services in proto/mayday/v1. */
export const rpc = {
  auth: createClient(AuthService, transport),
  users: createClient(UserService, transport),
  directory: createClient(DirectoryService, transport),
  incidents: createClient(IncidentService, transport),
  alerts: createClient(AlertService, transport),
  reports: createClient(ReportService, transport),
  policy: createClient(PolicyService, transport),
  agents: createClient(AgentService, transport),
  agentRuns: createClient(AgentRunService, transport),
  oncall: createClient(OnCallService, transport),
  escalation: createClient(EscalationService, transport),
  runbooks: createClient(RunbookService, transport),
  audit: createClient(AuditService, transport),
  history: createClient(HistoryService, transport),
};

export const items = <T>(p: Promise<{ items: T[] }>) => p.then((r) => r.items);

/** The text of an error for a person. A ConnectError also has its code in the message; the raw message is what the server wrote. */
export function errorText(e: unknown): string {
  if (e instanceof ConnectError) return e.rawMessage;
  return e instanceof Error ? e.message : String(e);
}

export type { LiveEvent };

/** An event that this tab makes itself, about the state of its stream. */
export const streamEvent = (type: "live.connected" | "live.disconnected"): LiveEvent => create(EventSchema, { type });

const events = createClient(EventService, transport);

/**
 * Live domain events. The first ping of each stream becomes "live.connected": events sent while the stream was down are lost,
 * so pages reload on it. Other pings are dropped. The iteration ends when the stream ends or the signal aborts.
 */
export async function* subscribeEvents(signal: AbortSignal, filter: { types: string[]; subjectIds: string[] }): AsyncGenerator<LiveEvent> {
  let connected = false;
  for await (const e of events.subscribe(filter, { signal })) {
    if (e.type !== "ping") yield e;
    else if (!connected) yield streamEvent("live.connected");
    connected = true;
  }
}
