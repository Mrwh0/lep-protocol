package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val COMMAND = "localpleb-escrow"
private const val COMMAND_DATA = "localpleb-command"
private const val PEER = "localpleb-peer"
private const val VERSION = "1"
private const val REQUEST_BYTES = 32
private val hexId = Regex("[0-9a-f]{64}")

@Serializable
enum class EscrowAction {
    @SerialName("escrow.fulfilled") FULFILLED,
    @SerialName("escrow.release.request") RELEASE,
    @SerialName("escrow.refund.request") REFUND,
    @SerialName("escrow.dispute.open") DISPUTE,
    @SerialName("escrow.status.request") STATUS;

    val slash get() = "/${name.lowercase()}"
}

@Serializable
data class EscrowCommand(
    val type: EscrowAction,
    @SerialName("order_id") val orderId: String,
    val revision: Long,
    @SerialName("request_id") val requestId: String,
    @SerialName("init_event_id") val initEventId: String? = null
) {
    init {
        require(hexId.matches(orderId) && hexId.matches(requestId))
        require(initEventId == null || hexId.matches(initEventId))
        require(revision > 0 || (type == EscrowAction.STATUS && revision == 0L))
    }

    fun message(author: String, operator: String) =
        EventFactory.createUnsignedEvent(author, CHAT_MESSAGE, Json.encodeToString(this), {
            p(operator)
            e(initEventId ?: orderId)
            if (initEventId != null) raw(ORDER_TAG, ORDER_PREFIX_V2 + orderId)
            raw(COMMAND, VERSION)
        })

    fun actionJson() = proposalJson.encodeToString(buildJsonObject {
        put("Type", "escrow.${type.name.lowercase()}")
        put("Command", type.slash)
        put("OrderId", orderId)
        put("Revision", revision)
        put("RequestId", requestId)
    })

    fun chatMessage(author: String, operator: String, peer: String, text: String): NostrEnvelope {
        val payload = Json.encodeToString(this)
        require(text == payload || text.trim() == type.slash || text == actionJson())
        require(hexId.matches(peer))
        require(peer != author && peer != operator && author != operator)
        return EventFactory.createUnsignedEvent(author, CHAT_MESSAGE, text, {
            p(operator)
            e(initEventId ?: orderId)
            if (initEventId != null) raw(ORDER_TAG, ORDER_PREFIX_V2 + orderId)
            raw(PEER, peer)
            if (text != payload) raw(COMMAND_DATA, payload)
            raw(COMMAND, VERSION)
        })
    }

    companion object {
        fun create(type: EscrowAction, order: OrderRequest, revision: Long) =
            create(type, order.orderId, revision).copy(initEventId = order.initEventId.takeIf { order.customerAssigned })

        fun create(type: EscrowAction, orderId: String, revision: Long) =
            EscrowCommand(type, orderId, revision, SecureRNG.nextBytes(REQUEST_BYTES).toHexString())

        fun isCommand(message: NostrEnvelope) = message.tags.lastOrNull() == listOf(COMMAND, VERSION)

        fun peer(message: NostrEnvelope) = message.tags.singleOrNull { it.firstOrNull() == PEER }?.getOrNull(1)

        fun parse(message: NostrEnvelope, operator: String): EscrowCommand {
            require(message.kind == CHAT_MESSAGE && isCommand(message))
            val data = message.tags.singleOrNull { it.firstOrNull() == COMMAND_DATA }?.getOrNull(1)
            val command = Json.decodeFromString<EscrowCommand>(data ?: message.content)
            val peer = peer(message)
            val expected = if (peer == null) command.message(message.pubkey, operator)
            else command.chatMessage(message.pubkey, operator, peer, message.content)
            require(message.tags == expected.tags)
            return command
        }
    }
}

@Serializable
enum class EscrowPhase(val title: String) {
    AWAITING_FUNDING("Awaiting payment"),
    UNCONFIRMED("Payment detected (unconfirmed)"),
    OUTPUT_MISSING("Funding output no longer available"),
    SETTLEMENT_HELD("Signed settlement paused"),
    FUNDED("Payment confirmed"),
    FULFILLED("Counterparty declared fulfillment"),
    RELEASE_REQUESTED("Release requested"),
    BROADCAST("Payout broadcast"),
    COMPLETED("Payout confirmed"),
    REFUND_REQUESTED("Refund requested"),
    REFUND_READY("Refund verified"),
    REFUNDED("Refund confirmed"),
    RESOLVED("Mediator decision signed"),
    DISPUTED("Dispute opened");

    fun actions() = when (this) {
        FUNDED -> listOf(EscrowAction.FULFILLED, EscrowAction.REFUND, EscrowAction.DISPUTE)
        FULFILLED -> listOf(EscrowAction.RELEASE, EscrowAction.REFUND, EscrowAction.DISPUTE)
        REFUND_READY -> listOf(EscrowAction.REFUND, EscrowAction.DISPUTE)
        RELEASE_REQUESTED, REFUND_REQUESTED -> listOf(EscrowAction.DISPUTE)
        else -> emptyList()
    }

    internal fun legacyActions() = if (this == FUNDED) FULFILLED.actions() else actions()

    fun commands() = listOf(EscrowAction.STATUS.slash) + actions().map { it.slash }

    fun roleCommands(structured: Boolean = true) = mapOf(
        (if (structured) INITIATOR else "Buyer") to traderActions(counterparty = false).map { it.slash },
        (if (structured) COUNTERPARTY else "Seller") to traderActions(counterparty = true).map { it.slash }
    )

    fun traderActions(counterparty: Boolean) = listOf(EscrowAction.STATUS) + actions().filter {
        when (it) {
            EscrowAction.RELEASE -> !counterparty
            EscrowAction.FULFILLED -> counterparty
            EscrowAction.REFUND -> if (this == REFUND_READY) !counterparty else counterparty
            EscrowAction.STATUS, EscrowAction.DISPUTE -> true
        }
    }
}

@Serializable
data class EscrowState(
    val status: EscrowPhase,
    @SerialName("requested_by") val requestedBy: String?,
    @SerialName("request_id") val requestId: String?,
    val error: String?,
    @SerialName("available_actions") val availableActions: List<EscrowAction>,
    val protocol: String,
    val network: String,
    @SerialName("required_confirmations") val requiredConfirmations: Int,
    @SerialName("role_commands") val roleCommands: Boolean = false,
    @SerialName("signed_fulfillment") val signedFulfillment: Boolean = false
) {
    fun commands(structured: Boolean) = status.roleCommands(structured).mapValues { (_, commands) ->
        commands.filter { slash -> slash == EscrowAction.STATUS.slash || availableActions.any { it.slash == slash } }
    }

    fun validate(order: OrderRequest, update: OrderUpdate) {
        require(protocol == "LEP-01" && network == order.network.id && requiredConfirmations == 1)
        val expectedActions = if (roleCommands) status.actions() else status.legacyActions()
        if (signedFulfillment) require(roleCommands && status == EscrowPhase.FUNDED && order.usesAgentKeys)
        val permitted = if (signedFulfillment) expectedActions - EscrowAction.FULFILLED else expectedActions
        validateActions(order, permitted)
        require(requestId == null || hexId.matches(requestId))
        require(error in listOf(null, "stale_revision", "action_unavailable"))
        val expected = fundingPhase(update.revision, update.receipt)
        if (requestedBy == null) require(status == expected)
        else {
            require(expected == EscrowPhase.FUNDED && validActor(order, update))
        }
    }

    private fun validateActions(order: OrderRequest, permitted: List<EscrowAction>) {
        // Older updates advertised a status-only refund request even after fulfillment.
        if (availableActions == permitted) return
        require(order.precommitted && status in setOf(EscrowPhase.FUNDED, EscrowPhase.FULFILLED))
        require(availableActions == permitted - EscrowAction.REFUND)
    }

    private fun validActor(order: OrderRequest, update: OrderUpdate): Boolean = when (status) {
        EscrowPhase.RESOLVED, EscrowPhase.SETTLEMENT_HELD -> order.precommitted && requestedBy == order.mediator
        EscrowPhase.BROADCAST, EscrowPhase.COMPLETED, EscrowPhase.REFUNDED ->
            order.precommitted && requestedBy == update.settlementActor(order)
        EscrowPhase.REFUND_READY -> order.precommitted && roleCommands && requestedBy == order.counterparty
        EscrowPhase.FULFILLED -> roleCommands && requestedBy == order.members[1]
        EscrowPhase.RELEASE_REQUESTED -> requester(order.initiator, order.counterparty)
        EscrowPhase.REFUND_REQUESTED -> requester(order.counterparty, order.initiator)
        EscrowPhase.DISPUTED -> requestedBy in order.members.take(2)
        else -> false
    }

    private fun requester(expected: String, legacy: String) =
        requestedBy == expected || (!roleCommands && requestedBy == legacy)
}

fun fundingPhase(revision: Long, receipt: RegtestReceipt?) = when {
    receipt?.confirmations == 0 -> EscrowPhase.UNCONFIRMED
    receipt != null -> EscrowPhase.FUNDED
    revision == 1L -> EscrowPhase.AWAITING_FUNDING
    else -> EscrowPhase.OUTPUT_MISSING
}
