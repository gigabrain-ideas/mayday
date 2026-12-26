import { Card } from "@/components/ui";

export function Stat({ label, value, sub, alert }: { label: string; value: React.ReactNode; sub?: string; alert?: string }) {
  return (
    <Card className="p-4">
      <div className="eyebrow">{label}</div>
      <div className="mt-2 text-[26px] font-light leading-none">{value}</div>
      {sub && <div className="mt-2 text-[12px] text-muted-foreground">{sub}</div>}
      {alert && <div className="mt-1 text-[12px] font-medium text-destructive">{alert}</div>}
    </Card>
  );
}
