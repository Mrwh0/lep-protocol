package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.models.NostrEnvelope

data class SigningRequest(
    val order: OrderRequest,
    val current: OrderUpdate,
    val proposal: NostrEnvelope,
    val contribution: NostrEnvelope?,
    val refund: Boolean = current.acceptingRefund
) {
    val sourceId get() = proposal.id
    val releasing get() = current.phase == EscrowPhase.FULFILLED || current.acceptingRefund
    val claiming get() = current.resolution != null
    val canRefund get() = !releasing && !refund && !claiming && (order.allowsCooperativeRefund ||
        (order.supportsAgreedRefund && current.phase == EscrowPhase.FUNDED &&
            current.state?.availableActions?.contains(EscrowAction.REFUND) == true))
}
