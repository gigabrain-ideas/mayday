/**
 * Browser tracing as OTLP/JSON. Every page gives a trace: the first page opens "page.load <route>", each later page opens
 * "page.view <route>". A click or a form submit opens a root span too; a page that the click opens is its child. Pages of
 * one incident or alert carry its key or id (mayday.incident.key, mayday.alert.id), as the server spans do. A live event opens a CONSUMER span below the server span that published it ("live <type>"). API calls
 * made while such a span is open are its CLIENT children, and each call sends a W3C traceparent header, so the server
 * spans continue the same trace. A span closes when its calls are done and nothing new started for QUIET_MS.
 * JavaScript has no async context in browsers: the open span is the latest one, so a call that starts in the short
 * window of another interaction joins that one.
 * Mayday relays the spans to the collector (MAYDAY_OTEL_BROWSER=true); when the relay answers 404, the page stops recording.
 */
import { accessToken } from "./oidc";

const RELAY = "/telemetry/v1/traces";
const FLUSH_MS = 5000;
const MAX_QUEUE = 512;
const BATCH = 200;
const UNTRACED = ["/mayday.v1.EventService/", RELAY];
const QUIET_MS = 300;
const MAX_OPEN_MS = 15_000;
/** Pages reload up to 3 s after a live event (RELOAD_SPREAD), so its span waits that long for their calls. */
const LIVE_OPEN_MS = 3_500;

type Attr = string | number | boolean;
interface Span {
  traceId: string; spanId: string; parentSpanId?: string; name: string; kind: number;
  start: number; end: number; attrs: Record<string, Attr>; error?: string; events?: { name: string; time: number; attrs: Record<string, Attr> }[];
}

const KIND_INTERNAL = 1;
const KIND_CLIENT = 3;
const KIND_CONSUMER = 5;

interface Interaction { span: Span; pending: number; startMs: number; minEndMs: number; last: number; closed: boolean; parent?: Interaction; quiet?: ReturnType<typeof setTimeout>; onClose?: (s: Span) => void }
let current: Interaction | undefined;
let enabled = true;
/** The relay answered 401 (the sign-in page): spans wait in the queue, and in sessionStorage across the sign-in redirect. */
let unauthorized = false;
const STORED = "mayday.telemetry.queue";
let queue: Span[] = [];
let timer: ReturnType<typeof setTimeout> | undefined;
const nativeFetch = globalThis.fetch.bind(globalThis);

const hex = (bytes: number) => Array.from(crypto.getRandomValues(new Uint8Array(bytes)), (b) => b.toString(16).padStart(2, "0")).join("");
const nowNs = () => Math.round((performance.timeOrigin + performance.now()) * 1e6);
const pathOf = (input: RequestInfo | URL) => new URL(input instanceof Request ? input.url : String(input), location.origin).pathname;

function record(span: Span) {
  if (!enabled) return;
  if (queue.length >= MAX_QUEUE) queue.shift();
  queue.push(span);
  if (queue.length >= BATCH) void flush();
  else timer ??= setTimeout(() => void flush(), FLUSH_MS);
}

function value(v: Attr) {
  if (typeof v === "boolean") return { boolValue: v };
  if (typeof v === "number") return Number.isInteger(v) ? { intValue: String(v) } : { doubleValue: v };
  return { stringValue: v };
}
const attributes = (a: Record<string, Attr>) => Object.entries(a).map(([key, v]) => ({ key, value: value(v) }));

function payload(spans: Span[]) {
  return JSON.stringify({
    resourceSpans: [{
      resource: { attributes: attributes({ "service.name": "mayday-web", "telemetry.sdk.language": "webjs", "user_agent.original": navigator.userAgent.slice(0, 300) }) },
      scopeSpans: [{
        scope: { name: "mayday-web" },
        spans: spans.map((s) => ({
          traceId: s.traceId, spanId: s.spanId, parentSpanId: s.parentSpanId, name: s.name, kind: s.kind,
          startTimeUnixNano: String(s.start), endTimeUnixNano: String(s.end), attributes: attributes(s.attrs),
          events: s.events?.map((e) => ({ name: e.name, timeUnixNano: String(e.time), attributes: attributes(e.attrs) })),
          status: s.error ? { code: 2, message: s.error } : { code: 0 },
        })),
      }],
    }],
  });
}

async function flush(keepalive = false) {
  clearTimeout(timer);
  timer = undefined;
  if (!enabled || queue.length === 0) return;
  const spans = queue.splice(0, BATCH);
  try {
    const token = await accessToken();
    const res = await nativeFetch(RELAY, {
      method: "POST", keepalive,
      headers: { "Content-Type": "application/json", "X-Requested-With": "mayday", ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      body: payload(spans),
    });
    if (res.status === 404) { enabled = false; queue = []; }
    unauthorized = res.status === 401;
    if (unauthorized) { queue = spans.concat(queue).slice(-MAX_QUEUE); return; }
  } catch { /* the next flush tries again with new spans */ }
  if (queue.length) timer ??= setTimeout(() => void flush(), FLUSH_MS);
}

interface Parent { traceId: string; spanId: string }

/** A sampled W3C traceparent, or undefined. */
export function parseTraceparent(tp: string | undefined): Parent | undefined {
  const m = /^00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})$/.exec(tp ?? "");
  if (!m || (parseInt(m[3], 16) & 1) === 0 || /^0+$/.test(m[1])) return undefined;
  return { traceId: m[1], spanId: m[2] };
}

/** Opens a span and makes it the current one. A [within] span stays open until this one closes. */
function open(name: string, kind: number, attrs: Record<string, Attr>, o: { parent?: Parent; within?: Interaction; start?: number; minOpenMs?: number; onClose?: (s: Span) => void } = {}) {
  const start = o.start ?? nowNs();
  const parent = o.within?.span ?? o.parent;
  const it: Interaction = {
    span: { traceId: parent?.traceId ?? hex(16), spanId: hex(8), parentSpanId: parent?.spanId, name, kind, start, end: start, attrs },
    pending: 0, startMs: performance.now(), minEndMs: performance.now() + (o.minOpenMs ?? 0), last: nowNs(), closed: false, parent: o.within, onClose: o.onClose,
  };
  if (o.within) { o.within.pending++; clearTimeout(o.within.quiet); }
  current = it;
  setTimeout(() => close(it), MAX_OPEN_MS);
  settle(it);
  return it;
}

function settle(it: Interaction) {
  clearTimeout(it.quiet);
  if (it.closed || it.pending > 0) return;
  it.quiet = setTimeout(() => close(it), Math.max(QUIET_MS, it.minEndMs - performance.now()));
}

function close(it: Interaction) {
  if (it.closed) return;
  it.closed = true;
  clearTimeout(it.quiet);
  it.span.end = Math.max(it.last, it.span.start);
  it.onClose?.(it.span);
  record(it.span);
  if (current === it) current = it.parent && !it.parent.closed ? it.parent : undefined;
  const up = it.parent;
  if (up && !up.closed) { up.pending--; up.last = Math.max(up.last, it.span.end); settle(up); }
}

const active = () => (current && !current.closed ? current : undefined);

/** Opens the span of a live event below the server span that published it. Call it right before the page reacts to the event. */
export function consume(e: { type: string; traceparent?: string }) {
  if (!enabled) return;
  open(`live ${e.type}`, KIND_CONSUMER, { "messaging.system": "mayday-live", "messaging.operation.type": "process", "mayday.event.type": e.type, ...pageAttrs() },
    { parent: parseTraceparent(e.traceparent), minOpenMs: LIVE_OPEN_MS });
}

function rpcName(path: string) {
  const m = /^\/(mayday\.v1\.[A-Za-z]+)\/([A-Za-z]+)$/.exec(path);
  return m ? { service: m[1], method: m[2] } : undefined;
}

/** A fetch that records a CLIENT span and sends traceparent. Streams of live events are not traced: they stay open for hours. */
export const tracedFetch: typeof fetch = async (input, init) => {
  const path = pathOf(input);
  if (!enabled || UNTRACED.some((p) => path.startsWith(p))) return nativeFetch(input, init);
  const it = active();
  const traceId = it?.span.traceId ?? hex(16);
  const parentSpanId = it?.span.spanId;
  const spanId = hex(8);
  const headers = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
  headers.set("traceparent", `00-${traceId}-${spanId}-01`);
  const method = (init?.method ?? (input instanceof Request ? input.method : "GET")).toUpperCase();
  const rpc = rpcName(path);
  const attrs: Record<string, Attr> = { "http.request.method": method, "url.path": path, ...pageAttrs() };
  if (rpc) Object.assign(attrs, { "rpc.system": "grpc_web", "rpc.service": rpc.service, "rpc.method": rpc.method });
  const start = nowNs();
  if (it) { it.pending++; clearTimeout(it.quiet); }
  const done = () => { if (it) { it.pending--; it.last = nowNs(); settle(it); } };
  try {
    const res = await nativeFetch(input, { ...init, headers });
    attrs["http.response.status_code"] = res.status;
    // Trailers-only gRPC-Web answers (errors) carry grpc-status as a header; a status in the trailer frame is not read.
    const grpc = res.headers.get("grpc-status");
    if (grpc) attrs["rpc.grpc.status_code"] = Number(grpc);
    const failed = res.status >= 500 || (grpc !== null && grpc !== "0");
    record({ traceId, spanId, parentSpanId, name: rpc ? `${rpc.service}/${rpc.method}` : `${method} ${path}`, kind: KIND_CLIENT, start, end: nowNs(), attrs,
      error: failed ? (grpc ? `grpc-status ${grpc}` : `HTTP ${res.status}`) : undefined });
    done();
    return res;
  } catch (e) {
    attrs["error.type"] = e instanceof DOMException ? e.name : "network";
    record({ traceId, spanId, parentSpanId, name: rpc ? `${rpc.service}/${rpc.method}` : `${method} ${path}`, kind: KIND_CLIENT, start, end: nowNs(), attrs, error: String(e) });
    done();
    throw e;
  }
};

/** Ids and keys in paths become placeholders, so route names stay few. */
export function routeOf(path: string) {
  return path.split("/").map((p) => (/^[A-Z]+-\d+$/.test(p) || /\d/.test(p) && p.length >= 8 ? ":id" : p)).join("/") || "/";
}

/** The route of the page, and the incident key or alert id of an incident or alert page. */
export function pageAttrs(path = location.pathname): Record<string, Attr> {
  const out: Record<string, Attr> = { "page.route": routeOf(path) };
  const [, section, id] = path.split("/");
  if (id && section === "incidents") out["mayday.incident.key"] = decodeURIComponent(id);
  if (id && section === "alerts") out["mayday.alert.id"] = decodeURIComponent(id);
  return out;
}

/** Navigation timings of the page load, added when the documentLoad span closes. */
function loadTimings(span: Span) {
  const nav = performance.getEntriesByType("navigation")[0] as PerformanceNavigationTiming | undefined;
  if (!nav) return;
  Object.assign(span.attrs, {
    "browser.ttfb_ms": Math.round(nav.responseStart - nav.requestStart),
    "browser.dom_interactive_ms": Math.round(nav.domInteractive),
    "browser.dom_content_loaded_ms": Math.round(nav.domContentLoadedEventEnd),
    "browser.load_event_ms": Math.round(nav.loadEventEnd),
    "browser.transfer_size": nav.transferSize,
  });
  const paint = performance.getEntriesByName("first-contentful-paint")[0];
  if (paint) span.attrs["browser.fcp_ms"] = Math.round(paint.startTime);
}

const TARGETS = "button,a[href],[role=button],[role=menuitem],[role=tab],[role=switch],[role=checkbox],[role=option],summary,input[type=submit]";

/** A label of the control: its accessible name for buttons, the route for links. Text that may hold incident data is left out. */
function labelOf(el: Element) {
  if (el instanceof HTMLAnchorElement) return routeOf(new URL(el.href, location.origin).pathname);
  const name = el.getAttribute("aria-label") ?? el.getAttribute("title") ?? (el.textContent ?? "");
  const text = name.replace(/\s+/g, " ").trim();
  return text.length <= 40 ? text : "";
}

function onClick(e: Event) {
  const el = (e.target as Element | null)?.closest?.(TARGETS);
  if (!el) return;
  open("click", KIND_INTERNAL, { "ui.element": el.getAttribute("role") ?? el.tagName.toLowerCase(), "ui.label": labelOf(el), ...pageAttrs() });
}

function onSubmit(e: Event) {
  const form = e.target as HTMLFormElement;
  open("submit", KIND_INTERNAL, { "ui.element": "form", "ui.label": form.getAttribute("aria-label") ?? form.name ?? "", ...pageAttrs() });
}

let shownPath = location.pathname;

/** Each page opens "page.view <route>". A page that a click or submit opened in the last 500 ms is the child of that span. */
function onNavigate() {
  if (location.pathname === shownPath) return;
  const attrs: Record<string, Attr> = { ...pageAttrs(), "page.from": routeOf(shownPath) };
  shownPath = location.pathname;
  const it = active();
  const trigger = it && it.span.kind === KIND_INTERNAL && !it.span.name.startsWith("page.") && performance.now() - it.startMs < 500 ? it : undefined;
  open(`page.view ${attrs["page.route"]}`, KIND_INTERNAL, attrs, { within: trigger });
}

function errorSpan(type: string, message: string, stack?: string) {
  const t = nowNs();
  const it = active();
  record({
    traceId: it?.span.traceId ?? hex(16), spanId: hex(8), parentSpanId: it?.span.spanId, name: "browser.error", kind: KIND_INTERNAL, start: t, end: t,
    attrs: { ...pageAttrs(), "error.type": type }, error: message.slice(0, 500),
    events: [{ name: "exception", time: t, attrs: { "exception.type": type, "exception.message": message.slice(0, 2000), "exception.stacktrace": (stack ?? "").slice(0, 4000) } }],
  });
}

/** Spans kept across the sign-in redirect go out with the first flush after sign-in. */
function restore() {
  try {
    const kept = JSON.parse(sessionStorage.getItem(STORED) ?? "[]") as Span[];
    sessionStorage.removeItem(STORED);
    kept.slice(-MAX_QUEUE).forEach(record);
  } catch { /* storage off or a broken value: start empty */ }
}

function keep() {
  try { sessionStorage.setItem(STORED, JSON.stringify(queue)); } catch { /* storage full or off */ }
}

export function startTelemetry() {
  restore();
  const attrs = pageAttrs();
  const load = open(`page.load ${attrs["page.route"]}`, KIND_INTERNAL, attrs, { start: Math.round(performance.timeOrigin * 1e6), minOpenMs: MAX_OPEN_MS, onClose: loadTimings });
  const loaded = () => { load.minEndMs = performance.now(); settle(load); };
  if (document.readyState === "complete") setTimeout(loaded, 0);
  else addEventListener("load", () => setTimeout(loaded, 0), { once: true });
  addEventListener("click", onClick, { capture: true });
  addEventListener("submit", onSubmit, { capture: true });
  addEventListener("popstate", onNavigate);
  const push = history.pushState.bind(history);
  history.pushState = (...args: Parameters<History["pushState"]>) => { push(...args); onNavigate(); };
  addEventListener("error", (e) => errorSpan(e.error?.name ?? "Error", e.message, e.error?.stack));
  addEventListener("unhandledrejection", (e) => {
    const r = e.reason;
    errorSpan(r?.name ?? "UnhandledRejection", r?.message ?? String(r), r?.stack);
  });
  addEventListener("visibilitychange", () => { if (document.visibilityState === "hidden" && !unauthorized) void flush(true); });
  addEventListener("pagehide", () => {
    if (current) close(current);
    if (unauthorized && queue.length) keep();
  });
}
