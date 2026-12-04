package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import mayday.shared.infrastructure.json.JSON

/** Converts a domain object to its stored JSON document and back. */
class DocumentCodec<T, D>(
    private val serializer: KSerializer<D>,
    private val toDocument: (T) -> D,
    private val toDomain: (D) -> T,
) {
    fun encode(value: T): String = JSON.encodeToString(serializer, toDocument(value))

    fun decode(json: String): T = toDomain(JSON.decodeFromString(serializer, json))

    fun encodeToElement(value: T): JsonElement = JSON.encodeToJsonElement(serializer, toDocument(value))

    fun decode(json: JsonElement): T = toDomain(JSON.decodeFromJsonElement(serializer, json))
}
