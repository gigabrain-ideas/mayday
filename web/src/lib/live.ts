import { Code, ConnectError } from "@connectrpc/connect";
import { subscribeEvents, type LiveEvent } from "./api";

type Listener = (e: LiveEvent) => void;
/** What a listener needs from the server: event types (exact, or a prefix such as "runbook.*") and the events of one subject. */
export interface Topic { types?: string[]; subject?: string }
/** Random delay, in ms, for reloads that every open tab makes after one event (lists, counts). */
export const RELOAD_SPREAD = 5000;
interface Entry { listener: Listener; topic: Topic }
const entries = new Set<Entry>();
let stream: { ctl: AbortController; key: string; members: Set<Entry> } | null = null;
let syncTimer: number | undefined;
let connectedBefore = false;

/**
 * Wait before reconnect attempt [n] (0 = first): a random time between 1 s and a limit that doubles from 10 s up to 60 s.
 * After a server restart every tab reconnects; the random spread and the growing limit keep them from arriving together.
 */
export function reconnectDelay(n: number, random = Math.random()) {
  return 1000 + random * Math.min(60_000, 10_000 * 2 ** n);
}

function emit(e: LiveEvent) { entries.forEach((x) => x.listener(e)); }

/** The union of what the mounted listeners need. The server sends only these events: most tabs never get escalation pages. */
function wanted() {
  const types = new Set<string>(), subjectIds = new Set<string>();
  entries.forEach(({ topic }) => { topic.types?.forEach((t) => types.add(t)); if (topic.subject) subjectIds.add(topic.subject); });
  if (!types.size && !subjectIds.size) types.add("ping");
  return { types: [...types].sort(), subjectIds: [...subjectIds].sort() };
}

/**
 * Keeps one stream with the filter the listeners need. When the filter changes (a page opens or closes), a new stream opens first and
 * the old one closes after the new one is connected. Each listener that joined before the stream connected, also on the first stream
 * of a page load, reloads once after it connects: a change between its load and the connect has no event on the stream.
 */
function syncLive() {
  window.clearTimeout(syncTimer);
  syncTimer = window.setTimeout(() => {
    const filter = wanted();
    const key = JSON.stringify(filter);
    if (stream?.key === key) return;
    const previous = stream;
    const ctl = new AbortController();
    const current = { ctl, key, members: new Set<Entry>() };
    stream = current;
    run(filter, ctl, () => {
      previous?.ctl.abort();
      const caughtUp: LiveEvent = { type: "live.connected", subjectId: "", teamIds: [], data: {} };
      const missed = [...entries].filter((e) => !previous?.members.has(e));
      current.members = new Set(entries);
      missed.forEach((e) => e.listener(caughtUp));
    });
  }, 50);
}

async function run(filter: { types: string[]; subjectIds: string[] }, ctl: AbortController, onFirstConnect: () => void) {
  let attempt = 0;
  let reconnect = false;
  let onConnected: (() => void) | null = onFirstConnect;
  while (!ctl.signal.aborted) {
    const started = Date.now();
    try {
      for await (const e of subscribeEvents(ctl.signal, filter)) {
        if (e.type === "live.connected") {
          onConnected?.();
          onConnected = null;
          // The first connect of this tab, or a stream that replaces another, is no resync: no event was lost.
          if (!reconnect || !connectedBefore) { connectedBefore = true; continue; }
        }
        emit(e);
      }
    } catch (e) {
      // Signed out (session expired, user disabled): show sign-in instead of retrying for ever.
      if (ConnectError.from(e).code === Code.Unauthenticated) {
        window.dispatchEvent(new Event("mayday:unauthenticated"));
        if (stream?.ctl === ctl) stream = null;
        return;
      }
    }
    if (ctl.signal.aborted) break;
    emit({ type: "live.disconnected", subjectId: "", teamIds: [], data: {} });
    reconnect = true;
    if (Date.now() - started > 60_000) attempt = 0;
    await new Promise((r) => setTimeout(r, reconnectDelay(attempt++)));
  }
}

export function closeLive() {
  stream?.ctl.abort();
  stream = null;
  connectedBefore = false;
}

/** Adds a listener and widens the stream to its topic. The result removes it again. */
export function listen(topic: Topic, listener: Listener) {
  const entry = { listener, topic };
  entries.add(entry);
  syncLive();
  return () => {
    entries.delete(entry);
    syncLive();
  };
}
