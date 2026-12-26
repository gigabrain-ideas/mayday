import { Plus, Trash2 } from "lucide-react";
import { Button, Input } from "@/components/ui";

export type HeaderRow = { name: string; value: string };

/** Editable name/value rows, for custom headers and token parameters. */
export function PairRows({ rows, onChange, locked, namePlaceholder, valuePlaceholder, addLabel }: {
  rows: HeaderRow[]; onChange: (r: HeaderRow[]) => void; locked: boolean; namePlaceholder: string; valuePlaceholder?: string; addLabel: string;
}) {
  return (
    <div className="space-y-2">
      {rows.map((r, i) => (
        <div key={i} className="flex gap-2">
          <Input aria-label="Name" value={r.name} readOnly={locked} placeholder={namePlaceholder}
            onChange={(e) => onChange(rows.map((x, j) => (j === i ? { ...x, name: e.target.value } : x)))} />
          <Input aria-label="Value" value={r.value} readOnly={locked} placeholder={valuePlaceholder}
            onChange={(e) => onChange(rows.map((x, j) => (j === i ? { ...x, value: e.target.value } : x)))} />
          {!locked && <Button type="button" variant="ghost" size="icon" aria-label="Remove" onClick={() => onChange(rows.filter((_, j) => j !== i))}><Trash2 /></Button>}
        </div>
      ))}
      {!locked && <Button type="button" variant="ghost" size="sm" onClick={() => onChange([...rows, { name: "", value: "" }])}><Plus /> {addLabel}</Button>}
    </div>
  );
}
