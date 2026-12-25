package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.tweakedPrivateKey
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.crypto.verifyHashSignatureSchnorr
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE

internal expect fun V6Award.buildSpend(): TraderSpend

/** Rebuild the award from the original deposit, never from transaction bytes in chat. */
class V6Award private constructor(
    val plan: Preauthorization, val refund: Boolean, val evidence: String, val cancellation: Boolean
) {
    constructor(plan: Preauthorization, refund: Boolean, evidence: String) : this(plan, refund, evidence, false)
    private val terms = plan.terms
    init {
        require(!terms.refund && evidence.matches(Regex("[0-9a-f]{64}")))
    }
    val recipient = if (refund) terms.initiator else terms.counterparty
    val destination = SettlementKey(terms.id, terms.id, refund).address(recipient)
    val service = if (refund) null else terms.service()
    val net = terms.sats - terms.mining - (service?.sats ?: 0L)
    val delay = plan.contract.disputeBlocks
    internal val path = refund.leaf()
    val spend = buildSpend()
    val outcome = if (cancellation) "cancel" else if (refund) "refund" else "payout"
    private val party = if (refund) 0 else 1

    fun checkFunding(coin: FundingCoin) {
        require(coin.network == "regtest" && coin.txid == plan.funding.txid && coin.index == plan.funding.vout)
        require(coin.sats == terms.sats && coin.script == plan.contract.scriptPubKey && coin.confirmations in delay..coin.tip)
    }

    private fun signature(identity: PrivateKey, index: Int, coin: FundingCoin, approved: TraderSpend): String {
        checkFunding(coin)
        require(approved == spend && identity.xOnlyPublicKey().value.toHexString() == terms.members[index])
        val child = tweakedPrivateKey(identity, orderTweak(terms.id, listOf("buyer", "seller", "operator")[index]))
        return try {
            require(child.publicKey().value.toHexString() == plan.keys[index])
            signHashSchnorr(spend.sighash.hexToByteArray(), child).toHexString()
        } finally {
            child.value.fill(0)
        }
    }

    private fun notice(sig: String, at: Long? = null) = EventFactory.createUnsignedEvent(terms.mediator, CHAT_MESSAGE,
        if (cancellation) "Agreed cancellation confirmed. Refund transaction: ${spend.txid}"
        else "Mediator award: $outcome. Transaction: ${spend.txid}", {
            terms.members.forEach { p(it) }
            e(terms.id)
            raw("localpleb-regtest-chat", "v1")
            raw(TAG, "$outcome:$evidence:${plan.attempt}:${plan.funding.signedHash}:$sig")
        }, at)

    fun issue(identity: PrivateKey, coin: FundingCoin, approved: TraderSpend) =
        notice(signature(identity, 2, coin, approved)).also { verify(it) }

    private fun verify(message: NostrEnvelope): String {
        val sig = message.tags.last().last().substringAfterLast(':')
        require(sig.length == 128 && message.sig.isNullOrEmpty())
        require(message.copy(sig = "", relayUrl = null) == notice(sig, message.createdAt))
        require(verifyHashSignatureSchnorr(spend.sighash.hexToByteArray(), sig.hexToByteArray(),
            plan.keys[2].drop(2).hexToByteArray()))
        return sig
    }

    fun claim(identity: PrivateKey, coin: FundingCoin, approved: TraderSpend, message: NostrEnvelope): String {
        val operator = verify(message)
        val trader = signature(identity, party, coin, approved)
        val script = plan.contract.script(path)
        val proof = plan.contract.controlBlock(path)
        check(script.length == 146 && proof.length == 194)
        val tx = spend.unsignedTx
        return tx.take(8) + "0001" + tx.drop(8).dropLast(8) +
            "0440${operator}40${trader}49${script}61$proof" + tx.takeLast(8)
    }

    companion object {
        const val TAG = "localpleb-v6-award"
        const val CONSENT = "localpleb-v6-cancel"

        fun consent(plan: Preauthorization, author: String, at: Long? = null): NostrEnvelope {
            require(author in plan.terms.members.take(2))
            val refund = V6Award(plan, true, "00".repeat(32))
            val funding = plan.funding
            return EventFactory.createUnsignedEvent(author, CHAT_MESSAGE,
                "I agree to cancel and refund ${refund.net} sats to the initiator. Transaction: ${refund.spend.txid}", {
                    plan.terms.members.forEach { p(it) }
                    e(plan.terms.id)
                    raw("localpleb-regtest-chat", "v1")
                    raw(CONSENT, "${plan.attempt}:${funding.txid}:${funding.vout}:${funding.signedHash}")
                }, at)
        }

        /** Inputs must be authenticated inner rumors, never embedded claims about the other trader. */
        fun consents(plan: Preauthorization, messages: List<NostrEnvelope>): List<NostrEnvelope> =
            plan.terms.members.take(2).mapNotNull { author ->
                val candidates = messages.filter { it.pubkey == author && it.sig.isNullOrEmpty() &&
                    it.tags.lastOrNull()?.firstOrNull() == CONSENT && it.tags.contains(listOf("e", plan.terms.id)) &&
                    it.tags.last().getOrNull(1)?.startsWith("${plan.attempt}:") == true &&
                    it.copy(sig = "", relayUrl = null) == consent(plan, author, it.createdAt)
                }.distinctBy { it.id }
                require(candidates.size <= 1) { "Conflicting cancellation approvals" }
                candidates.singleOrNull()
            }

        fun cancellation(plan: Preauthorization, messages: List<NostrEnvelope>): V6Award {
            val approvals = consents(plan, messages)
            require(approvals.size == 2) { "Both traders must approve the same refund" }
            val digest = sha256("LocalPleb/v6/cancel:${approvals[0].id}:${approvals[1].id}".encodeToByteArray())
            return V6Award(plan, true, digest.toHexString(), true)
        }

        /** Caller authenticates the NIP-17 seal before supplying the inner rumor. */
        fun read(plan: Preauthorization, message: NostrEnvelope, approvals: List<NostrEnvelope> = emptyList()): V6Award {
            require(message.pubkey == plan.terms.mediator)
            val tag = message.tags.last()
            require(tag.size == 2 && tag.first() == TAG && tag[1].length <= 350)
            val fields = tag[1].split(':')
            require(fields.size == 5)
            val result = if (fields[0] == "cancel") cancellation(plan, approvals)
                else V6Award(plan, fields[0] == "refund", fields[1])
            return result.also { it.verify(message) }
        }
    }
}
