import { KeyRound, LifeBuoy } from "lucide-react";
import { signIn } from "@/lib/oidc";
import { Button, Card } from "@/components/ui";

export function LoginPage({ failed }: { failed: boolean }) {
  return (
    <div className="flex min-h-screen items-center justify-center p-4">
      <Card className="w-full max-w-sm p-8 animate-in">
        <div className="mb-8 flex flex-col items-center gap-3 text-center">
          <LifeBuoy className="size-8" strokeWidth={1.75} />
          <div className="text-[13px] font-semibold uppercase tracking-[0.22em]">Mayday! Mayday!</div>
          <p className="text-muted-foreground">Incident management with agents on your side.</p>
        </div>
        {failed && <p role="alert" className="mb-4 text-center text-destructive">The sign-in did not complete. Sign in again.</p>}
        <Button className="w-full" size="lg" onClick={() => void signIn()}>
          <KeyRound /> Sign in
        </Button>
      </Card>
    </div>
  );
}
