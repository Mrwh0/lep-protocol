package com.localpleb.shared.nostr

import com.localpleb.shared.nostr.models.AuthMessage
import com.localpleb.shared.nostr.models.ClosedMessage
import com.localpleb.shared.nostr.models.EoseMessage
import com.localpleb.shared.nostr.models.EventMessage
import com.localpleb.shared.nostr.models.Filter
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.models.NoticeMessage
import com.localpleb.shared.nostr.models.OkMessage
import com.localpleb.shared.nostr.models.PublicationResult
import com.localpleb.shared.nostr.models.PublicationStatus
import com.localpleb.shared.nostr.models.RelayMessage
import io.github.aakira.napier.Napier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal object RelayProtocol {
    private const val MESSAGE_INDEX = 3
    private val json = Json { ignoreUnknownKeys = true }

    fun request(id: String, filters: List<Filter>): String {
        val encoded = filters.joinToString(",") { json.encodeToString(Filter.serializer(), it) }
        return """["REQ","$id",$encoded]"""
    }

    fun publish(event: NostrEnvelope): String =
        """["EVENT",${json.encodeToString(NostrEnvelope.serializer(), event)}]"""

    fun parse(text: String, relay: String, subscription: String? = null): RelayMessage? = try {
        (json.parseToJsonElement(text) as? JsonArray)?.message(relay, subscription)
    } catch (e: IllegalArgumentException) {
        Napier.w(e) { "[nostr] malformed message from $relay" }
        null
    }

    private fun JsonArray.value(index: Int) = (getOrNull(index) as? JsonPrimitive)?.contentOrNull

    private fun JsonArray.message(relay: String, subscription: String?): RelayMessage? {
        val arg = value(1) ?: return null
        val type = value(0)
        val addressed = type == "EVENT" || type == "EOSE" || type == "CLOSED"
        return when {
            addressed && subscription != null && arg != subscription -> null
            else -> decodeMessage(type, relay, arg)
        }
    }

    private fun JsonArray.decodeMessage(type: String?, relay: String, arg: String): RelayMessage? =
        when (type) {
            "EVENT" -> getOrNull(2)?.let {
                val event = json.decodeFromJsonElement(NostrEnvelope.serializer(), it)
                EventMessage(event.copy(relayUrl = relay), relay)
            }
            "EOSE" -> EoseMessage(relay, arg)
            "NOTICE" -> NoticeMessage(relay, arg)
            "AUTH" -> AuthMessage(relay, arg)
            "CLOSED" -> ClosedMessage(relay, arg, value(2).orEmpty())
            "OK" -> value(MESSAGE_INDEX)?.let { message ->
                val saved = (getOrNull(2) as? JsonPrimitive)?.booleanOrNull ?: false
                OkMessage(relay, arg, saved, message)
            }
            else -> null
        }
}

internal fun OkMessage.result(): PublicationResult {
    val status = when {
        saved -> PublicationStatus.SUCCESS
        message.startsWith("duplicate:") -> PublicationStatus.DUPLICATE
        message.startsWith("pow:") -> PublicationStatus.POW
        message.startsWith("rate-limited:") -> PublicationStatus.RATE_LIMITED
        message.startsWith("invalid:") -> PublicationStatus.INVALID
        message.startsWith("error:") -> PublicationStatus.ERROR
        else -> PublicationStatus.FAILED
    }
    return PublicationResult(status, if (saved && message.isEmpty()) "event saved" else message)
}
