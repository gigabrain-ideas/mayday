package mayday.audit.domain.secondary

import mayday.audit.domain.model.AuditRecord

/** Port to the line format of the stream. The hash covers the encoded line, so an encoding never changes. */
interface AuditRecordCodec {
    fun encode(record: AuditRecord): String

    /** The record of a line, or null when the line is not a record. */
    fun decode(line: String): AuditRecord?

    /** True when an object in the line has the same key two times. [decode] keeps one value only, so the hash cannot show the other. */
    fun hasRepeatedKey(line: String): Boolean
}
