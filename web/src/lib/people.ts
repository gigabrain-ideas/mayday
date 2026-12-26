import { useEffect, useState, useSyncExternalStore } from "react";
import type { User } from "@/gen/mayday/v1/identity_pb";
import { rpc } from "./api";

/**
 * Names of people, looked up on demand. An org can have far more people than one page, so the interface never loads them all:
 * a name asks the server in a batch, and pickers search the server.
 */
type People = ReadonlyMap<string, User | null>;
let known: People = new Map();
const waiting = new Set<string>();
const asked = new Set<string>();
const subscribers = new Set<() => void>();
let timer: number | undefined;

function publish(next: People) {
  known = next;
  subscribers.forEach((s) => s());
}

const subscribe = (s: () => void) => { subscribers.add(s); return () => { subscribers.delete(s); }; };
const usePeople = () => useSyncExternalStore(subscribe, () => known);

async function flush() {
  timer = undefined;
  const ids = [...waiting];
  waiting.clear();
  for (let i = 0; i < ids.length; i += 500) {
    const chunk = ids.slice(i, i + 500);
    try {
      const page = await rpc.users.listUsers({ ids: chunk });
      publish(new Map([...known, ...chunk.map((id) => [id, null] as const), ...page.items.map((u) => [u.id, u] as const)]));
    } catch { /* asked again after the next render */ } finally {
      chunk.forEach((id) => asked.delete(id));
    }
  }
}

function lookUp(id: string | undefined) {
  if (!id || known.has(id) || asked.has(id)) return;
  asked.add(id);
  waiting.add(id);
  timer ??= window.setTimeout(flush, 10);
}

/** Drops all names, for example after a rename. Every mounted name asks the server again. */
export function forgetPeople() {
  publish(new Map());
}

/** The person, null when the server does not know the id, undefined while the lookup runs. */
export function usePerson(id: string | undefined): User | null | undefined {
  const people = usePeople();
  useEffect(() => lookUp(id));
  return id ? people.get(id) : undefined;
}

/** Looks up these people and gives the function that names them. */
export function useUserName(ids: (string | undefined)[]): (id?: string) => string {
  const people = usePeople();
  useEffect(() => ids.forEach(lookUp));
  return (id) => {
    if (!id) return "—";
    const u = people.get(id);
    return u ? u.name : u === null ? "Unknown" : "…";
  };
}

/** People that match [q] (name or email, at least 2 characters), searched on the server. */
export function usePeopleSearch(q: string, limit = 50): User[] {
  const [found, setFound] = useState<User[]>([]);
  useEffect(() => {
    let live = true;
    const text = q.trim();
    const t = window.setTimeout(() => {
      if (text.length < 2) { setFound([]); return; }
      rpc.users.listUsers({ q: text, limit })
        .then((p) => {
          if (!live) return;
          publish(new Map([...known, ...p.items.map((u) => [u.id, u] as const)]));
          setFound(p.items.filter((u) => !u.disabled));
        })
        .catch(() => {});
    }, text.length < 2 ? 0 : 200);
    return () => { live = false; window.clearTimeout(t); };
  }, [q, limit]);
  return found;
}
