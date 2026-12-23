import { useId, useState } from "react";
import type { User } from "@/gen/mayday/v1/identity_pb";
import { Input } from "@/components/ui";
import { usePeopleSearch, usePerson } from "@/lib/people";

/** Typeahead for one person: suggestions appear under the field after 2 characters. */
export function PersonSelect({ label, placeholder, value = "", onPick, exclude, disabled }: {
  label: string; placeholder: string; value?: string; onPick: (id: string) => void; exclude?: (u: User) => boolean; disabled?: boolean;
}) {
  const [q, setQ] = useState("");
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const listId = useId();
  const found = usePeopleSearch(q).filter((u) => !exclude?.(u));
  const picked = usePerson(value);
  const shown = open && q.trim().length >= 2;
  const pick = (u: User) => { onPick(u.id); setQ(""); setOpen(false); };
  const close = () => { setQ(""); setOpen(false); };
  const onKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      setOpen(true);
      if (found.length) setActive((a) => (a + (e.key === "ArrowDown" ? 1 : found.length - 1)) % found.length);
    } else if (e.key === "Enter" && shown && found[active]) {
      e.preventDefault();
      pick(found[active]);
    } else if (e.key === "Escape" && open) {
      e.preventDefault();
      close();
    }
  };
  return (
    <div className="relative">
      <Input role="combobox" aria-label={label} aria-autocomplete="list" aria-expanded={shown} aria-controls={listId}
        aria-activedescendant={shown && found[active] ? `${listId}-${active}` : undefined} autoComplete="off" disabled={disabled}
        value={open ? q : picked ? `${picked.name} · ${picked.email}` : ""} placeholder={open ? "Type a name or email" : placeholder}
        onFocus={() => setOpen(true)} onBlur={close} onKeyDown={onKeyDown}
        onChange={(e) => { setQ(e.target.value); setActive(0); setOpen(true); }} />
      {shown && (
        <ul id={listId} role="listbox" aria-label={label}
          className="absolute z-50 mt-1 max-h-72 w-full overflow-y-auto rounded-md border bg-card/95 p-1 shadow-lg backdrop-blur animate-in">
          {found.map((u, i) => (
            <li key={u.id} id={`${listId}-${i}`} role="option" aria-selected={i === active}
              className={`cursor-pointer rounded px-2 py-1.5 text-[13px] ${i === active ? "bg-accent" : ""}`}
              onMouseEnter={() => setActive(i)} onMouseDown={(e) => { e.preventDefault(); pick(u); }}>
              {u.name} <span className="text-muted-foreground">· {u.email}</span>
            </li>
          ))}
          {found.length === 0 && <li className="px-2 py-1.5 text-[13px] text-muted-foreground">No matches</li>}
        </ul>
      )}
    </div>
  );
}
