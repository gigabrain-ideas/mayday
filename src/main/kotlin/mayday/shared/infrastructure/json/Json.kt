package mayday.shared.infrastructure.json

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import mayday.shared.domain.model.Ids
import java.time.Instant
import java.util.UUID

object InstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("Instant", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: Instant,
    ) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

typealias Ts =
    @Serializable(InstantSerializer::class)
    Instant

val JSON =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

object UuidSerializer : KSerializer<UUID> {
    override val descriptor = PrimitiveSerialDescriptor("Uuid", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: UUID,
    ) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): UUID = Ids.of(decoder.decodeString())
}

typealias Id =
    @Serializable(UuidSerializer::class)
    UUID

/** A UUID that may be absent. Proto sends an absent id as "". */
@OptIn(ExperimentalSerializationApi::class)
object OptionalUuidSerializer : KSerializer<UUID?> {
    override val descriptor = PrimitiveSerialDescriptor("OptionalUuid", PrimitiveKind.STRING).nullable

    override fun serialize(
        encoder: Encoder,
        value: UUID?,
    ) = if (value == null) encoder.encodeNull() else encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): UUID? =
        if (decoder.decodeNotNullMark()) Ids.ofOrNull(decoder.decodeString()) else decoder.decodeNull()
}

typealias OptionalId =
    @Serializable(OptionalUuidSerializer::class)
    UUID?
