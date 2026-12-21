package com.localpleb.shared.nostr.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Nostr public key in bech32 (npub) format. */
data class NostrPublicKey(val npub: String)

/** Nostr private key in bech32 (nsec) format. */
data class NostrPrivateKey(val nsec: String)

@Serializable
data class Filter(
    val ids: List<String>? = null,
    val authors: List<String>? = null,
    val kinds: List<Int>? = null,
    @SerialName("#d")
    val d: List<String>? = null,
    @SerialName("#t")
    val t: List<String>? = null,
    @SerialName("#a")
    val a: List<String>? = null,
    @SerialName("#e")
    val e: List<String>? = null,
    @SerialName("#p")
    val p: List<String>? = null,
    @SerialName("#k")
    val k: List<String>? = null,
    @SerialName("#subject")
    val subject: List<String>? = null,
    val limit: Int? = null,
    val since: Long? = null,
    val until: Long? = null
)

/**
 * Protocol-level, generic Nostr event envelope. Parse [content] into a
 * specific data class per kind as needed.
 */
@Serializable
data class NostrEnvelope(
    val id: String,
    val pubkey: String,
    @SerialName("created_at") val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val sig: String? = null,
    // Which relay sent this event (set by the data source, not serialized)
    val relayUrl: String? = null
)

/** Stall event content, kind 30017 (NIP-15). */
@Serializable
data class StallContent(
    val id: String,
    val name: String,
    val description: String? = null,
    val currency: String,
    val shipping: List<ShippingZone> = emptyList()
)

@Serializable
data class ShippingZone(
    val id: String,
    val name: String? = null,
    val cost: Float,
    val regions: List<String>? = null,
    val countries: List<String>? = null
)

@Serializable
enum class ListingDirection(val label: String, val authorFunds: Boolean, val buying: Boolean) {
    SELL_FOR_BTC("Sell for BTC", false, false),
    BUY_WITH_BTC("Buy with BTC", true, true),
    SELL_BTC("Sell BTC", true, false),
    BUY_BTC("Buy BTC", false, true)
}

/** Product event content, kind 30018 (NIP-15). */
@Serializable
data class ProductContent(
    val id: String,
    @SerialName("stall_id") val stallId: String,
    val name: String,
    val description: String? = null,
    val images: List<String>? = null,
    val currency: String,
    val price: Float,
    val quantity: Int? = null,
    val specs: List<List<String>> = emptyList(),
    val shipping: List<ProductShippingZone> = emptyList(),
    @SerialName("localpleb_direction") val direction: ListingDirection? = null
) {
    val authorFunds get() = direction?.authorFunds
}

@Serializable
data class ProductShippingZone(
    val id: String,
    val cost: Float
)

// kind 14
@Serializable
data class DirectMessageContent(val content: String)

// kind 13
@Serializable
data class SealContent(val content: String)

// kind 1059
@Serializable
data class GiftWrapContent(val content: String)

/** Parse a NostrEnvelope from a JsonObject. */
fun parseNostrEnvelope(
    obj: kotlinx.serialization.json.JsonObject,
    json: kotlinx.serialization.json.Json,
): NostrEnvelope = json.decodeFromJsonElement(NostrEnvelope.serializer(), obj)

/** A message received from a Nostr relay. */
sealed class RelayMessage

data class EventMessage(val event: NostrEnvelope, val relayUrl: String) : RelayMessage()

data class NoticeMessage(val relayUrl: String, val message: String) : RelayMessage()

/** End-of-stored-events for a subscription. */
data class EoseMessage(val relayUrl: String, val subscriptionId: String) : RelayMessage()

/** NIP-20 command result for an EVENT submission. */
data class OkMessage(
    val relayUrl: String,
    val eventId: String,
    val saved: Boolean,
    val message: String
) : RelayMessage()

/** NIP-42 AUTH challenge from a relay. */
data class AuthMessage(val relayUrl: String, val challenge: String) : RelayMessage()

/** The relay closed a subscription. */
data class ClosedMessage(
    val relayUrl: String,
    val subscriptionId: String,
    val message: String
) : RelayMessage()

/** Result of publishing an event to a single relay. */
data class PublicationResult(
    val status: PublicationStatus,
    val message: String? = null
)

@Serializable
enum class PublicationStatus {
    SUCCESS,
    DUPLICATE,
    POW,
    RATE_LIMITED,
    INVALID,
    FAILED,
    AUTH_REQUIRED,
    NOTICE,
    ERROR
}
