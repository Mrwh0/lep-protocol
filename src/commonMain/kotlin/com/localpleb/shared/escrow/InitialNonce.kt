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

internal const val INITIAL_PRODUCT = "localpleb-escrow-init-v3"
private const val WINDOW_SECONDS = 86400L

val OrderRequest.deadline get() = rumor.createdAt + WINDOW_SECONDS

fun OrderRequest.expired(now: Long = Clock.System.now().epochSeconds) =
    precommitted && now >= deadline

/** The final rumor ID includes the nonce. Bind keys to the signed terms and random invitation first. */
internal fun initialKeyReference(body: String, session: String) =
    taggedHash("LocalPleb/AgentEscrow/v3", session.hexToByteArray() + body.encodeToByteArray()).toHexString()

internal fun initialContent(body: String, session: String, createdAt: Long, nonce: String): String {
    validatePublicNonce(nonce)
    val fields = Json.parseToJsonElement(body).jsonObject + mapOf(
        "SessionId" to JsonPrimitive(session),
        "ExpiresAt" to JsonPrimitive(createdAt + WINDOW_SECONDS),
        "PublicNonce" to JsonPrimitive(nonce)
    )
    return proposalJson.encodeToString(JsonObject(fields))
}

internal fun NostrEnvelope.initialPublicNonce() =
    Json.parseToJsonElement(content).jsonObject.getValue("PublicNonce").jsonPrimitive.content

internal fun NostrEnvelope.validateInit(format: String, body: String, session: String, price: Float): String {
    if (format == EXTERNAL_PRODUCT || format == INITIAL_PRODUCT) require(price >= MIN_ESCROW_SATS)
    if (format != INITIAL_PRODUCT) {
        require(content == body)
        return id
    }
    return validateInitial(body, session)
}

internal expect fun initialNonce(contract: RegtestEscrow, seed: ByteArray): String

internal fun OrderRequest.initialBinding(): String =
    sha256("LocalPleb/nonce/v3:regtest:$initiator:${rumor.id}".encodeToByteArray()).toHexString()

/** The draft is never sent. The caller may publish only after durable encrypted insertion. */
suspend fun NonceJournal.initiate(draft: OrderRequest): OrderRequest {
    require(draft.externalFunding && !draft.precommitted)
    val source = draft.rumor
    val session = draft.invitationId
    val reference = initialKeyReference(source.content, session)
    val seed = SecureRNG.nextBytes(SEED_SIZE)
    try {
        val nonce = initialNonce(agentContract(reference, draft.members), seed)
        val content = initialContent(source.content, session, source.createdAt, nonce)
        val rumor = EventFactory.createUnsignedEvent(source.pubkey, source.kind, content, {
            val direct = draft.listing == null
            val tags = if (direct) source.tags else source.tags.dropLast(1)
            tags.forEach { (key, value) -> raw(key, value) }
            if (direct) raw(DIRECT_INIT, DIRECT_VERSION) else raw(INITIAL_PRODUCT, source.tags.last().last())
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
    require(precommitted && plan.orderId == rumor.id)
    return plan.offer(invitationId, deadline, rumor.initialPublicNonce(), this)
}

fun OrderRequest.initialValidation(plan: ReleaseProposal): SigningValidation {
    val offer = initialOffer(plan)
    return SigningValidation(rumor.id, offer.sessionId, offer.expiresAt)
}
