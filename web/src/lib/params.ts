import { useSearchParams } from "react-router";

/** The filters of a page in its address, so that a link opens the page with the same filters. A list is separated by commas. */
export function useUrlFilters() {
  const [params, setParams] = useSearchParams();
  return {
    get: (key: string) => params.get(key) ?? undefined,
    list: (key: string) => params.get(key)?.split(",").filter(Boolean),
    /** Sets a filter. An empty value removes it, or stays in the address with [keepEmpty] when a missing filter has a default. */
    set: (key: string, value: string | string[], keepEmpty = false) => {
      const next = new URLSearchParams(params);
      const text = Array.isArray(value) ? value.join(",") : value;
      if (text || keepEmpty) next.set(key, text); else next.delete(key);
      setParams(next, { replace: true });
    },
  };
}
