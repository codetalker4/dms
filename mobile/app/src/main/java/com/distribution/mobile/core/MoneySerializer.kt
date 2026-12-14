package com.distribution.mobile.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.jsonPrimitive

/** Keeps decimal money as text on device and JSON numbers on the wire. */
object MoneySerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("DecimalMoney", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): String = if (decoder is JsonDecoder) decoder.decodeJsonElement().jsonPrimitive.content else decoder.decodeString()
    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: String) {
        require(value.toBigDecimalOrNull() != null)
        if (encoder is JsonEncoder) encoder.encodeJsonElement(JsonUnquotedLiteral(value)) else encoder.encodeString(value)
    }
}
