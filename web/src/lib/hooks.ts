import { useCallback, useEffect, useRef, useState } from "react";
import { Code, ConnectError } from "@connectrpc/connect";
import { subscribeEvents, type ApiError, type LiveEvent } from "./api";
import { consume } from "./telemetry";

type Listener = (e: LiveEvent) => void;
/** What a listener needs from the server: event types (exact, or a prefix such as "runbook.*") and the events of one subject. */
export interface Topic { types?: string[]; subject?: string }
/** Random delay, in ms, for reloads that every open tab makes after one event (lists, counts). */
export const RELOAD_SPREAD = 5000;
type Entry = { listener: Listener; topic: Topic };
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

/** Signals that events were lost (a reconnect, or the server says so): every listener reloads. */
const RESYNC = new Set(["live.connected", "events.resync"]);

/**
 * Subscribe to live domain events. [topic] tells the server which events this listener needs; the filter decides which of them are
 * relevant. "live.connected" and "events.resync" always pass, with at least [RELOAD_SPREAD], because each page must reload after
 * events were lost. Events that arrive while a call is due join that call, which gets the last of them. [spreadMs] adds a random delay
 * up to that value: one event reaches every open tab at the same moment, and the spread keeps their reloads from reaching the server
 * at the same moment.
 */
export function useLive(topic: Topic, filter: (type: string, subjectId: string, data: Record<string, string>) => boolean, onEvent: (e: LiveEvent) => void, spreadMs = 0,
  immediate = false) {
  const ref = useRef({ filter, onEvent, spreadMs, immediate });
  ref.current = { filter, onEvent, spreadMs, immediate };
  const topicKey = JSON.stringify(topic);
  useEffect(() => {
    let timer: number | undefined;
    let last: LiveEvent | undefined;
    let stale = false;
    const listener: Listener = (e) => {
      const resync = RESYNC.has(e.type);
      if (!resync && !ref.current.filter(e.type, e.subjectId, e.data)) return;
      // Immediate listeners patch their data from each event; only a resync waits and reloads.
      if (ref.current.immediate && !resync) { ref.current.onEvent(e); return; }
      last = e;
      // A hidden tab only remembers the event; it reloads once when it becomes visible again.
      if (document.hidden) { stale = true; return; }
      timer ??= window.setTimeout(() => {
        timer = undefined;
        consume(last!);
        ref.current.onEvent(last!);
      }, 150 + Math.random() * (resync ? Math.max(ref.current.spreadMs, RELOAD_SPREAD) : ref.current.spreadMs));
    };
    const onVisible = () => {
      if (document.hidden || !stale) return;
      stale = false;
      ref.current.onEvent(last!);
    };
    const entry = { listener, topic: JSON.parse(topicKey) as Topic };
    entries.add(entry);
    syncLive();
    document.addEventListener("visibilitychange", onVisible);
    return () => {
      entries.delete(entry);
      syncLive();
      document.removeEventListener("visibilitychange", onVisible);
      window.clearTimeout(timer);
    };
  }, [topicKey]);
}

/**
 * A reload after a random delay up to [RELOAD_SPREAD]; calls in that time join it. For a list that patches itself from events and
 * reloads only when an event cannot be applied.
 */
export function useSpreadReload(reload: () => void) {
  const timer = useRef<number | undefined>(undefined);
  const fn = useRef(reload);
  fn.current = reload;
  useEffect(() => () => window.clearTimeout(timer.current), []);
  return useCallback(() => {
    timer.current ??= window.setTimeout(() => { timer.current = undefined; fn.current(); }, 150 + Math.random() * RELOAD_SPREAD);
  }, []);
}

/** Loads data with the loader. It reloads when a dependency changes. A null loader loads nothing. */
export function useQuery<T>(loader: (() => Promise<T>) | null, deps: unknown[] = []) {
  const [data, setData] = useState<T | undefined>();
  const [error, setError] = useState<ApiError | undefined>();
  const [loading, setLoading] = useState(true);
  const seq = useRef(0);
  const fn = useRef(loader);
  fn.current = loader;
  const enabled = loader !== null;
  const reload = useCallback(async () => {
    const load = fn.current;
    if (!load) return;
    const n = ++seq.current;
    try {
      const d = await load();
      if (n === seq.current) {
        setData(d);
        setError(undefined);
      }
    } catch (e) {
      if (n === seq.current) setError(e as ApiError);
    } finally {
      if (n === seq.current) setLoading(false);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [enabled, ...deps]);
  useEffect(() => {
    setLoading(true);
    reload();
  }, [reload]);
  return { data, error, loading, reload, setData };
}

type SpeechRecognitionLike = {
  continuous: boolean; interimResults: boolean; lang: string;
  onresult: ((e: { resultIndex: number; results: ArrayLike<{ isFinal: boolean; 0: { transcript: string } }> }) => void) | null;
  onend: (() => void) | null; onerror: (() => void) | null; start(): void; stop(): void;
};

/** Voice dictation with the browser's Web Speech API. Returns null support when the browser has none. */
export function useDictation(onText: (text: string) => void) {
  const Ctor = (window as unknown as { SpeechRecognition?: new () => SpeechRecognitionLike; webkitSpeechRecognition?: new () => SpeechRecognitionLike });
  const Impl = Ctor.SpeechRecognition ?? Ctor.webkitSpeechRecognition;
  const [listening, setListening] = useState(false);
  const rec = useRef<SpeechRecognitionLike | null>(null);
  const cb = useRef(onText);
  cb.current = onText;
  const toggle = useCallback(() => {
    if (!Impl) return;
    if (listening) {
      rec.current?.stop();
      return;
    }
    const r = new Impl();
    r.continuous = true;
    r.interimResults = false;
    r.lang = navigator.language || "en-US";
    r.onresult = (e) => {
      for (let i = e.resultIndex; i < e.results.length; i++) if (e.results[i].isFinal) cb.current(e.results[i][0].transcript.trim());
    };
    r.onend = () => setListening(false);
    r.onerror = () => setListening(false);
    rec.current = r;
    r.start();
    setListening(true);
  }, [Impl, listening]);
  useEffect(() => () => rec.current?.stop(), []);
  return { supported: !!Impl, listening, toggle };
}
