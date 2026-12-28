package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.crypto.util.taggedHash
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Clock

private const val WINDOW_SECONDS = 86400L

val OrderRequest.deadline get() = rumor.createdAt + WINDOW_SECONDS

fun OrderRequest.expired(now: Long = Clock.System.now().epochSeconds) =
    precommitted && now >= deadline

/** The final init event ID includes the nonce. Bind keys to the terms and order ID first. */
internal fun initialKeyReference(body: String, session: String, network: BitcoinNetwork = BitcoinNetwork.REGTEST) =
    taggedHash(network.scoped("LocalPleb/AgentEscrow/v3"), session.hexToByteArray() + body.encodeToByteArray()).toHexString()

internal fun initialContent(
    body: String, session: String, createdAt: Long, nonce: String, compact: Boolean = false,
    customerAssigned: Boolean = compact
): String {
    validatePubnonce(nonce)
    val fields = Json.parseToJsonElement(body).jsonObject + mapOf(
        (if (customerAssigned) "OrderId" else "SessionId") to JsonPrimitive(session),
        "ExpiresAt" to JsonPrimitive(createdAt + WINDOW_SECONDS),
        "PublicNonce" to JsonPrimitive(nonce)
    )
    return if (compact) JsonObject(fields).compactFields().toString() else proposalJson.encodeToString(JsonObject(fields))
}

internal fun NostrEnvelope.initialPubnonce() =
    requireNotNull(initField("PublicNonce")).jsonPrimitive.content

internal expect fun initialNonce(contract: RegtestEscrow, seed: ByteArray): String

internal fun OrderRequest.initialBinding(): String =
    sha256("LocalPleb/nonce/v3:${network.domain}:$initiator:${rumor.id}".encodeToByteArray()).toHexString()

/** All new seller-last orders use the same encoding. Never select it from relay hints. */
suspend fun NonceJournal.initiate(draft: OrderRequest, asyncV6: Boolean = false): OrderRequest =
    initiateOrder(draft, asyncV6, compact = asyncV6)

internal suspend fun NonceJournal.initiateOrder(draft: OrderRequest, asyncV6: Boolean, compact: Boolean): OrderRequest {
    require(!compact || asyncV6)
    require(draft.externalFunding && !draft.precommitted)
    draft.network.requireSigning()
    val source = draft.rumor
    val session = draft.sessionId
    require(!compact || draft.orderId == session)
    require(asyncV6 || draft.network == BitcoinNetwork.REGTEST)
    val body = source.content.withTreeTerms(draft.order.sats, asyncV6).onChain(draft.network).wireTerms(compact)
    val reference = initialKeyReference(body, session, draft.network)
    val seed = SecureRNG.nextBytes(SEED_SIZE)
    try {
        val tree = agentContract(reference, draft.members, draft.network, threeLeaf = true, preauthorized = asyncV6)
        val nonce = if (asyncV6) tree.beforeFunding(0, seed) else initialNonce(tree, seed)
        val content = initialContent(body, session, source.createdAt, nonce, compact)
        val rumor = EventFactory.createUnsignedEvent(source.pubkey, source.kind, content, {
            val direct = draft.listing == null
            val tags = if (direct) source.tags else source.tags.dropLast(1)
            tags.forEach { (key, value) ->
                raw(key, if (compact && key == ORDER_TAG) ORDER_PREFIX_V2 + session else value)
            }
            val tag = when {
                compact -> if (direct) COMPACT_DIRECT else COMPACT_PRODUCT
                asyncV6 -> if (direct) ASYNC_DIRECT else ASYNC_PRODUCT
                else -> if (direct) TREE_DIRECT else TREE_PRODUCT
            }
            raw(tag, if (direct) DIRECT_VERSION else source.tags.last().last())
        }, source.createdAt)
        val request = OrderRequest.parse(rumor, draft.mediator)
        check(request.keyReference == reference)
        insert(request.initialBinding(), seed)
        return request
    } finally {
        seed.fill(0)
    }
}

fun OrderRequest.initialOffer(plan: ReleaseProposal): SigningPacket {
    require(precommitted && plan.orderId == orderId)
    return plan.offer(sessionId, deadline, rumor.initialPubnonce(), this)
}

fun OrderRequest.initialValidation(plan: ReleaseProposal): SigningValidation {
    val offer = initialOffer(plan)
    return SigningValidation(rumor.id, offer.sessionId, offer.expiresAt)
}
