import { useEffect } from "react";

/** Keeps the element of a link in the middle of the window while the page around it loads: 3 seconds, or until the person scrolls. */
export function useKeepInView(id: string | null, ready: boolean) {
  useEffect(() => {
    const el = ready && id ? document.getElementById(id) : null;
    if (!el) return;
    const center = () => el.scrollIntoView({ block: "center" });
    center();
    const layout = new ResizeObserver(center);
    layout.observe(document.body);
    const stop = () => layout.disconnect();
    const timer = setTimeout(stop, 3000);
    const inputs = ["wheel", "touchstart", "keydown"];
    inputs.forEach((e) => addEventListener(e, stop, { once: true }));
    return () => { stop(); clearTimeout(timer); inputs.forEach((e) => removeEventListener(e, stop)); };
  }, [ready, id]);
}
