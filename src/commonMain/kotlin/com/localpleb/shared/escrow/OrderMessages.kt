package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.models.ProductContent
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE
import com.localpleb.shared.nostr.verify
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private const val PRODUCT = "localpleb-product"
private const val PREVIEW_PRODUCT = "localpleb-escrow-preview-v1"
private const val AGENT_PRODUCT = "localpleb-regtest-agent-product-v1"
private const val UPDATE = "localpleb-regtest-v1"
private const val PAYMENT_REQUEST = "escrow.payment.request"
private const val FUNDING_REQUEST = "escrow.funding.request"
private const val PRODUCT_KIND = 30018
private const val MAX_LISTING_BYTES = 12_000
private const val PARTICIPANTS = 3
private val productJson = Json { ignoreUnknownKeys = true }
private val messageJson = Json { prettyPrint = true }
private const val DIGIT_GROUP = 3

private fun OrderUpdate.requestType() = if (type == FUNDING_REQUEST) FUNDING_REQUEST else PAYMENT_REQUEST

fun TestOrder.amountLabel(): String {
    val amount = sats.toString().reversed().chunked(DIGIT_GROUP).joinToString(",").reversed()
    return if (exampleAmount) "$amount sats (example)" else "$amount sats"
}

@Serializable
data class FundingNotice(
    val txid: String,
    val vout: Int,
    @SerialName("amount_sat") val amountSat: Long,
    val status: String,
    val confirmations: Int
)

@Serializable
data class SigningValidation(val reference: String, val sessionId: String, val expiresAt: Long) {
    init {
        val id = Regex("[0-9a-f]{64}")
        require(reference.matches(id) && sessionId.matches(id) && expiresAt > 0)
    }
}

@Serializable
data class OrderUpdate(
    val revision: Long,
    val quote: RegtestQuote,
    val receipt: RegtestReceipt?,
    val state: EscrowState? = null,
    val type: String? = null,
    @SerialName("payment_uri") val paymentUri: String? = null,
    @SerialName("available_commands") val availableCommands: List<String>? = null,
    val funding: FundingNotice? = null,
    val validation: SigningValidation? = null,
    val settlement: ReleaseProposal? = null,
    val payout: PayoutNotice? = null,
    val resolution: Resolution? = null
) {
    val phase get() = state?.status ?: fundingPhase(revision, receipt)
    val signingReady get() = validation != null &&
        phase in setOf(EscrowPhase.FUNDED, EscrowPhase.REFUND_REQUESTED)
    val acceptingRefund get() = phase == EscrowPhase.REFUND_READY

    internal fun content(legacy: Boolean = false, structured: Boolean = false): String =
        messageJson.encodeToString(buildJsonObject {
        val request = phase == EscrowPhase.AWAITING_FUNDING
        put("Type", messageType(legacy, structured))
        if (request || legacy) {
            put("Asset", "BTC")
            put("Unit", "sats")
            put("Amount", quote.amountSat)
            put("Network", "regtest")
        }
        if (request) put("Address", quote.address)
        receipt?.let {
            put("TxId", it.txid)
            if (structured) put("Vout", it.index)
            put("Confirmations", it.confirmations)
            if (!legacy && it.confirmations > 0) {
                put("MediationUnlockHeight", it.height.toLong() + quote.delayBlocks)
            }
        }
        if (request || legacy || structured) put("OrderId", quote.reference)
        if (structured) put("Revision", revision)
        putValidation(this)
        putPayout(this)
        resolution?.putFields(this, quote.amountSat)
        put("Commands", commandJson(structured))
        put("Status", messageStatus(legacy))
        state?.requestedBy?.let { put("RequestedBy", it) }
        state?.error?.let { put("Error", it) }
    })

    internal fun validateSigning(order: OrderRequest) {
        validatePayout(order)
        require((phase == EscrowPhase.RESOLVED) == (resolution != null))
        resolution?.verify(order, requireNotNull(receipt))
        validateSettlement(order)
        if (validation == null) return
        require(order.usesAgentKeys && state?.roleCommands == true && receipt != null)
        require(signingReady || phase == EscrowPhase.FULFILLED || acceptingRefund)
    }

    private fun validateSettlement(order: OrderRequest) {
        if (acceptingRefund) {
            require(validation != null)
            require(settlement == order.releaseProposal(requireNotNull(receipt), revision - 1, true))
        } else if (order.precommitted && signingReady) {
            val plan = order.releaseProposal(requireNotNull(receipt), revision, phase == EscrowPhase.REFUND_REQUESTED)
            require(settlement == plan && validation == order.initialValidation(plan))
        } else require(settlement == null)
    }

    private fun putValidation(body: JsonObjectBuilder) {
        val proof = validation ?: return
        val fulfilled = phase == EscrowPhase.FULFILLED || acceptingRefund
        require(fulfilled || signingReady)
        body.put("Reference", proof.reference)
        body.put("SessionId", proof.sessionId)
        body.put("ExpiresAt", proof.expiresAt)
        settlement?.let {
            body.put("SettlementTxId", it.txid)
            body.put("Destination", it.destination)
            body.put("InputSat", it.inputSat)
            body.put(if (phase == EscrowPhase.FUNDED) "PayoutSat" else "RefundSat", it.sellerSat)
            body.put("FeeSat", it.feeSat)
            body.put("UnsignedTx", it.unsignedTx)
            body.put("PSBT", it.psbt)
        }
        body.putJsonObject("Validation") {
            put("FundingConfirmed", true)
            put("FundingUnspent", true)
            put("PSBT", "verified")
            put("PublicNonce", "verified")
            put("PartialSignatures", if (fulfilled) 1 else 0)
            if (fulfilled) put("CounterpartySignature", "verified")
        }
    }

    private fun messageType(legacy: Boolean, structured: Boolean) = when {
        legacy -> requireNotNull(type)
        payout != null || resolution != null -> eventType()
        phase != EscrowPhase.AWAITING_FUNDING -> "escrow.update"
        structured -> "escrow.contract"
        else -> "escrow.request"
    }

    private fun commandJson(structured: Boolean) = when {
        resolution != null -> Json.encodeToJsonElement(resolution.commands())
        signingReady && phase == EscrowPhase.REFUND_REQUESTED -> Json.encodeToJsonElement(
            phase.roleCommands().mapValues { (role, actions) ->
                if (role == COUNTERPARTY) actions + EscrowAction.REFUND.slash else actions
            })
        signingReady -> Json.encodeToJsonElement(phase.roleCommands(structured))
        structured -> Json.encodeToJsonElement(state?.commands(true) ?: emptyMap())
        state?.roleCommands == true -> Json.encodeToJsonElement(state.commands(false))
        else -> Json.encodeToJsonElement(requireNotNull(availableCommands))
    }

    private fun messageStatus(legacy: Boolean) = when {
        legacy -> funding?.status ?: "pending"
        signingReady && phase == EscrowPhase.FUNDED -> "ready"
        phase == EscrowPhase.AWAITING_FUNDING -> "pending"
        phase == EscrowPhase.FUNDED -> "confirmed"
        else -> phase.name.lowercase()
    }

    fun actionsFor(account: String, order: OrderRequest?): List<EscrowAction> {
        if (order == null || account !in order.members.take(2)) return emptyList()
        // A legacy flat list never grants permissions outside the current role policy.
        return phase.traderActions(counterparty = account == order.counterparty).filter {
            it.slash in availableCommands.orEmpty()
        }
    }

    private fun eventType() = when (phase) {
        EscrowPhase.RESOLVED -> "escrow.resolution"
        EscrowPhase.BROADCAST -> "escrow.broadcast"
        EscrowPhase.COMPLETED -> "escrow.completed"
        EscrowPhase.AWAITING_FUNDING -> requestType()
        EscrowPhase.UNCONFIRMED -> "escrow.funding.detected"
        EscrowPhase.OUTPUT_MISSING -> "escrow.funding.missing"
        EscrowPhase.FUNDED -> "escrow.funded"
        EscrowPhase.FULFILLED -> "escrow.fulfilled"
        EscrowPhase.RELEASE_REQUESTED -> "escrow.release.requested"
        EscrowPhase.REFUND_REQUESTED -> "escrow.refund.requested"
        EscrowPhase.REFUND_READY -> "escrow.refund.ready"
        EscrowPhase.REFUNDED -> "escrow.refunded"
        EscrowPhase.DISPUTED -> "escrow.dispute.opened"
    }

    internal fun withMetadata(legacyHelp: Boolean = false): OrderUpdate {
        val uri = if (phase == EscrowPhase.AWAITING_FUNDING) quote.paymentUri else null
        val commands = state?.let { listOf("/status") + it.availableActions.map(EscrowAction::slash) }.orEmpty()
        val notice = receipt?.let {
            val status = if (it.confirmations == 0) "unconfirmed" else "confirmed"
            FundingNotice(it.txid, it.index, quote.amountSat, status, it.confirmations)
        }
        val advertised = if (legacyHelp) listOf("/help") + commands else commands
        return copy(type = eventType(), paymentUri = uri, availableCommands = advertised, funding = notice)
    }
}

/** Call only on the authenticated inner rumor, never on a relay-supplied unsigned event. */
class OrderRequest private constructor(
    val rumor: NostrEnvelope,
    val members: List<String>,
    val listing: NostrEnvelope?,
    private val terms: OrderTerms,
    val invitationId: String,
    val keyReference: String
) {
    val order = terms.order
    val title = terms.title
    private val format = rumor.tags.last().first()
    val precommitted = format == INITIAL_PRODUCT || format == DIRECT_INIT
    val externalFunding = listing == null || precommitted || format == EXTERNAL_PRODUCT
    val structured = externalFunding || format == INIT_PRODUCT || format == PREVIEW_PRODUCT
    val usesAgentKeys = externalFunding || format == INIT_PRODUCT || format == AGENT_PRODUCT
    val initiator get() = members.first()
    val counterparty get() = members[1]
    val mediator get() = members.last()
    val agentEscrow by lazy { if (usesAgentKeys) agentContract(keyReference, members) else null }
    val agentAddresses by lazy { agentEscrow?.addresses(keyReference, members) }

    fun reply(update: OrderUpdate): NostrEnvelope {
        val formatted = update.withMetadata()
        return envelope(formatted, formatted.content(structured = structured))
    }

    // Old signed rumors must remain verifiable without rewriting their original content.
    private fun legacyReplyText(update: OrderUpdate): String = buildString {
        val pending = update.phase == EscrowPhase.AWAITING_FUNDING
        append(if (pending) "Escrow created" else update.phase.title)
        update.state?.requestedBy?.let { append(if (it == members.first()) " by buyer" else " by seller") }
        append("\n\nAmount: ${order.amountLabel()}\nNetwork: regtest")
        if (pending) append("\nAddress:\n${update.quote.address}")
        update.receipt?.let { append("\nConfirmations: ${it.confirmations}\nTXID: ${it.txid}") }
        if (!pending) append("\nOrder ID: ${order.reference}")
        update.availableCommands?.let { append("\n\nCommands: ${it.joinToString(" ")}") }
    }

    private fun envelope(update: OrderUpdate, text: String): NostrEnvelope {
        require(update.quote.reference == rumor.id)
        return EventFactory.createUnsignedEvent(members.last(), CHAT_MESSAGE, text, {
            members.forEach { p(it) }
            listing?.let { subject(it.id) }
            e(rumor.id)
            raw(UPDATE, Json.encodeToString(update))
        })
    }

    fun readReply(message: NostrEnvelope): OrderUpdate {
        require(message.kind == CHAT_MESSAGE && message.pubkey == members.last())
        val update = Json.decodeFromString<OrderUpdate>(message.tags.last().last())
        val legacy = update.isLegacy()
        // Validate old messages with their original command list, but never offer help as an action.
        val formatted = update.withMetadata(legacyHelp = update.availableCommands?.firstOrNull() == "/help")
        val expected = when {
            legacy -> update.copy(funding = null)
            update.funding == null && update.phase != EscrowPhase.UNCONFIRMED -> formatted.copy(funding = null)
            else -> formatted
        }
        require(update.revision > 0 && message.tags == envelope(expected, message.content).tags)
        val valid = when {
            structured -> update == formatted && message.content == formatted.content(structured = true)
            legacy -> message.content == update.phase.title || message.content == update.legacyText()
            message.content.startsWith("{") -> update == formatted && formatted.matchesContent(message.content)
            else -> message.content == legacyReplyText(update)
        }
        require(valid)
        update.quote.validate(order.reference, order.sats, agentEscrow)
        update.state?.validate(this, update)
        update.validateSigning(this)
        return update.withMetadata()
    }

    companion object {
        /** Local draft only. NonceJournal.initiate creates the first sendable rumor. */
        fun direct(
            initiator: String, counterparty: String, mediator: String, sats: Long, description: String
        ): OrderRequest {
            val roles = RegtestInvitation(null, initiator, counterparty, mediator)
            val members = listOf(initiator, counterparty, mediator)
            val terms = DirectTerms(sats, description)
            val draft = roles.create(initiator, terms.content(members))
            return directRequest(draft, roles, terms)
        }

        private fun directRequest(
            rumor: NostrEnvelope, roles: RegtestInvitation, terms: DirectTerms
        ): OrderRequest {
            val draft = !isRequest(rumor)
            val invitation = if (draft) rumor else rumor.copy(tags = rumor.tags.dropLast(1))
            val session = roles.validateOrderTags(invitation)
            val members = listOf(roles.buyer, roles.seller, roles.mediator)
            val order = TestOrder(rumor.id, terms.sats.toFloat(), "SAT")
            val reference = if (draft) rumor.id else rumor.validateInitial(terms.content(members), session)
            val title = "Escrow ${rumor.id.take(ORDER_PREFIX)}"
            return OrderRequest(rumor, members, null, OrderTerms(title, order), session, reference)
        }

        private fun parseDirect(rumor: NostrEnvelope, operator: String): OrderRequest {
            require(rumor.tags.last() == listOf(DIRECT_INIT, DIRECT_VERSION))
            val peer = requireNotNull(rumor.tags.getOrNull(1)?.getOrNull(1))
            val roles = RegtestInvitation(null, rumor.pubkey, peer, operator)
            return directRequest(rumor, roles, DirectTerms.read(rumor.content))
        }

        fun create(
            initiator: String,
            operator: String,
            listing: NostrEnvelope,
            agent: Boolean = false,
            counterparty: String = listing.pubkey
        ): OrderRequest {
            val roles = RegtestInvitation(listing.id, initiator, counterparty, operator)
            val text = initContent(listOf(initiator, counterparty, operator), listing,
                productJson.decodeFromString(listing.content))
            val invitation = roles.create(initiator, text)
            val rumor = EventFactory.createUnsignedEvent(initiator, CHAT_MESSAGE, invitation.content, {
                invitation.tags.forEach { (key, value) -> raw(key, value) }
                val tag = if (agent) EXTERNAL_PRODUCT else PREVIEW_PRODUCT
                raw(tag, Json.encodeToString(listing.copy(relayUrl = null)))
            })
            return parse(rumor, operator)
        }

        fun parse(rumor: NostrEnvelope, operator: String): OrderRequest {
            val tag = rumor.tags.last()
            require(isRequest(rumor) && tag.size == 2 && tag.last().encodeToByteArray().size <= MAX_LISTING_BYTES)
            if (tag.first() == DIRECT_INIT) return parseDirect(rumor, operator)
            val listing = Json.decodeFromString<NostrEnvelope>(tag.last())
            require(listing.kind == PRODUCT_KIND && listing.verify())
            val structured = tag.first() in setOf(INIT_PRODUCT, EXTERNAL_PRODUCT, INITIAL_PRODUCT, PREVIEW_PRODUCT)
            val counterparty = if (structured) rumor.tags[1][1] else listing.pubkey
            val members = listOf(rumor.pubkey, counterparty, operator)
            require(members.distinct().size == PARTICIPANTS)
            val invite = RegtestInvitation(listing.id, rumor.pubkey, counterparty, operator)
            val product = productJson.decodeFromString<ProductContent>(listing.content)
            require(product.name.isNotBlank() && product.price.isFinite() && product.price >= 0)
            val session = invite.validateOrderTags(rumor.copy(tags = rumor.tags.dropLast(1)))
            val reference = if (structured) {
                val body = initContent(members, listing, product)
                rumor.validateInit(tag.first(), body, session, product.price)
            } else rumor.id
            val order = TestOrder(rumor.id, product.price, product.currency)
            return OrderRequest(rumor, members, listing, OrderTerms(product.name, order), session, reference)
        }

        fun isRequest(message: NostrEnvelope) = when (message.tags.lastOrNull()?.firstOrNull()) {
            PRODUCT, AGENT_PRODUCT, INIT_PRODUCT, EXTERNAL_PRODUCT, INITIAL_PRODUCT,
            PREVIEW_PRODUCT, DIRECT_INIT -> true
            else -> false
        }
        fun isUpdate(message: NostrEnvelope) = message.tags.lastOrNull()?.firstOrNull() == UPDATE
    }
}

private class OrderTerms(val title: String, val order: TestOrder)

private fun OrderUpdate.isLegacy() = type == null && paymentUri == null && availableCommands == null

private fun OrderUpdate.matchesContent(text: String): Boolean {
    val alias = if (type == PAYMENT_REQUEST) FUNDING_REQUEST else PAYMENT_REQUEST
    return text == content() || text == content(legacy = true) ||
        (phase == EscrowPhase.AWAITING_FUNDING && text == copy(type = alias).content(legacy = true))
}

private fun OrderUpdate.legacyText(): String = when {
    state == null && receipt == null -> "Regtest contract preview"
    phase == EscrowPhase.FUNDED -> "Regtest funding confirmed"
    phase == EscrowPhase.AWAITING_FUNDING -> "Waiting for test funding"
    else -> phase.title
}
