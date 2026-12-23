import { SubjectKind } from "@/gen/mayday/v1/agents_pb";

export interface Subject { kind: SubjectKind; ref: string }
