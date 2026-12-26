import { Copy } from "lucide-react";
import { useToast } from "@/lib/toast";
import { Button, Field, Input } from "@/components/ui";

export function SecretOnce({ label, value }: { label: string; value: string }) {
  const toast = useToast();
  return (
    <Field label={label} hint="Copy it now. Mayday stores it encrypted and shows it only once.">
      <div className="flex gap-2">
        <Input readOnly value={value} onFocus={(e) => e.target.select()} className="font-mono read-only:opacity-100" />
        <Button variant="outline" size="icon" aria-label="Copy" onClick={() => navigator.clipboard.writeText(value).then(() => toast.show("Copied."))}><Copy /></Button>
      </div>
    </Field>
  );
}
