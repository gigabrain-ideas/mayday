import { useCallback, useEffect, useEffectEvent, useRef, useState } from "react";
import { ConnectError } from "@connectrpc/connect";
import type { LiveEvent } from "./api";
import { listen, RELOAD_SPREAD, type Topic } from "./live";
import { consume } from "./telemetry";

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
  const relevant = useEffectEvent(filter);
  const react = useEffectEvent(onEvent);
  const delay = useEffectEvent((resync: boolean) => 150 + Math.random() * (resync ? Math.max(spreadMs, RELOAD_SPREAD) : spreadMs));
  const topicKey = JSON.stringify(topic);
  useEffect(() => {
    let timer: number | undefined;
    let last: LiveEvent | undefined;
    let stale = false;
    const stop = listen(JSON.parse(topicKey) as Topic, (e) => {
      const resync = RESYNC.has(e.type);
      if (!resync && !relevant(e.type, e.subjectId, e.data)) return;
      // Immediate listeners patch their data from each event; only a resync waits and reloads.
      if (immediate && !resync) { react(e); return; }
      last = e;
      // A hidden tab only remembers the event; it reloads once when it becomes visible again.
      if (document.hidden) { stale = true; return; }
      timer ??= window.setTimeout(() => {
        timer = undefined;
        consume(last!);
        react(last!);
      }, delay(resync));
    });
    const onVisible = () => {
      if (document.hidden || !stale) return;
      stale = false;
      react(last!);
    };
    document.addEventListener("visibilitychange", onVisible);
    return () => {
      stop();
      document.removeEventListener("visibilitychange", onVisible);
      window.clearTimeout(timer);
    };
  }, [topicKey, immediate]);
}

/**
 * A reload after a random delay up to [RELOAD_SPREAD]; calls in that time join it. For a list that patches itself from events and
 * reloads only when an event cannot be applied.
 */
export function useSpreadReload(reload: () => void) {
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(timer.current), []);
  return useCallback(() => {
    timer.current ??= window.setTimeout(() => { timer.current = undefined; reload(); }, 150 + Math.random() * RELOAD_SPREAD);
  }, [reload]);
}

/**
 * Loads data with the loader, again when a dependency changes and on [reload]. A null loader loads nothing. The data of the last
 * load stays until the next one answers. When that one fails, only data of the same dependencies stays. An answer that a later load
 * overtook is dropped.
 */
export function useQuery<T>(loader: (() => Promise<T>) | null, deps: (string | number | boolean | undefined)[] = []) {
  const key = loader && JSON.stringify(deps);
  const [state, setState] = useState<{ data?: T; error?: ConnectError; loaded?: string }>({});
  const [round, setRound] = useState(0);
  const load = useEffectEvent(() => loader!());
  useEffect(() => {
    if (key === null) return;
    let overtaken = false;
    load().then(
      (data) => { if (!overtaken) setState({ data, loaded: key }); },
      (e: unknown) => { if (!overtaken) setState((s) => ({ data: s.loaded === key ? s.data : undefined, error: ConnectError.from(e), loaded: key })); },
    );
    return () => { overtaken = true; };
  }, [key, round]);
  const reload = useCallback(() => setRound((n) => n + 1), []);
  const update = useCallback((change: (data: T) => T) => setState((s) => (s.data === undefined ? s : { ...s, data: change(s.data) })), []);
  const setData = useCallback((data: T) => setState((s) => ({ ...s, data })), []);
  return { data: state.data, error: state.error, loading: key === null || state.loaded !== key, reload, setData, update };
}

/** A query that loads again after a live event of one of these types, at a random moment in [RELOAD_SPREAD]. */
export function useLiveQuery<T>(loader: () => Promise<T>, deps: (string | number | boolean | undefined)[], types: string[]) {
  const query = useQuery(loader, deps);
  useLive({ types }, (type) => types.some((t) => (t.endsWith("*") ? type.startsWith(t.slice(0, -1)) : t === type)), query.reload, RELOAD_SPREAD);
  return query;
}
