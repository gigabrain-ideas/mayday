import { Bot, Cog, User as UserIcon } from "lucide-react";
import { ActorKind, type Actor } from "@/gen/mayday/v1/common_pb";
import { useUserName } from "@/lib/people";

export function ActorIcon({ actor, className = "size-4" }: { actor?: Actor; className?: string }) {
  if (actor?.kind === ActorKind.AGENT) return <Bot className={className} strokeWidth={2} />;
  if (actor?.kind === ActorKind.SYSTEM) return <Cog className={className} strokeWidth={2} />;
  return <UserIcon className={className} strokeWidth={2} />;
}

export function ActorName({ actor }: { actor?: Actor }) {
  const userName = useUserName([actor?.onBehalfOf]);
  return (
    <span>
      {actor?.name}
      {actor?.onBehalfOf && <span className="text-muted-foreground"> for {userName(actor.onBehalfOf)}</span>}
    </span>
  );
}
