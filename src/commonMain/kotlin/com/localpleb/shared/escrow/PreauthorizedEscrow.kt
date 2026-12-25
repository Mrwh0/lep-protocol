package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.tweakedPrivateKey
import com.localpleb.shared.crypto.util.SecureRNG
import com.localpleb.shared.crypto.util.sha256
import com.localpleb.shared.crypto.util.taggedHash
import com.localpleb.shared.crypto.verifyHashSignatureSchnorr
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val V6_RECOVERY_BLOCKS = 1008
private val hex32v6 = Regex("[0-9a-f]{64}")
private const val INITIATOR_INDEX = 0
private const val COUNTERPARTY_INDEX = 1
private const val MEDIATOR_INDEX = 2

/** Explicitly selected Regtest terms. Do not promote a v5 order or infer consent from a relay message. */
@Serializable
data class PreauthorizedEscrow(
    val invitation: String, val initiator: String, val counterparty: String, val mediator: String,
    val sats: Long, val refund: Boolean, val mining: Long
) {
    val members get() = listOf(initiator, counterparty, mediator)
    val serviceSat get() = if (refund) 0L else payoutServiceFee(sats)
    val net get() = sats - serviceSat - mining

    init {
        require(hex32v6.matches(invitation) && members.all(hex32v6::matches) && members.distinct().size == 3)
        require(sats in directAmounts && mining in 1..(sats - serviceSat - P2TR_DUST))
    }

    val id get() = taggedHash("LocalPleb/regtest/v6", Json.encodeToString(this).encodeToByteArray()).toHexString()
    fun contract() = agentContract(id, members, threeLeaf = true, preauthorized = true)
    fun destination() = SettlementKey(id, id, refund).address(if (refund) initiator else counterparty)
    fun service() = if (serviceSat == 0L) null else
        MediatorOutput(serviceSat, SettlementKey(id, id, false, mediatorFee = true).address(mediator))

    fun invitationMessage() = message(initiator, "init", Json.encodeToString(this))

    /** Compare to the terms already reviewed by this recipient, not values chosen by the sender. */
    fun checkInvitation(rumor: NostrEnvelope) = checkMessage(rumor, initiator, "init", Json.encodeToString(this))

    /** Read an authenticated initiator rumor against independently approved trade terms. */
    fun readSetup(rumor: NostrEnvelope): FundingSetup {
        require(rumor.content.length <= 12_000)
        checkMessage(rumor, initiator, "setup", rumor.content)
        val setup = Json.decodeFromString<FundingSetup>(rumor.content)
        require(Json.encodeToString(setup) == rumor.content)
        setup.plan(this)
        return setup
    }

    /** Caller must pin accepted attempts and reject abandoned IDs even after a process restart. */
    fun readProposal(rumor: NostrEnvelope, expected: FundingCommitment): Preauthorization {
        require(rumor.content.length <= 512)
        checkMessage(rumor, initiator, "funding", rumor.content)
        val attempt = rumor.content.substringBefore(':')
        return Preauthorization(this, expected, attempt).also { it.checkProposal(rumor) }
    }

    internal fun message(author: String, type: String, body: String, at: Long? = null): NostrEnvelope =
        EventFactory.createUnsignedEvent(author, CHAT_MESSAGE, body, {
            members.forEach { p(it) }
            e(id)
            raw("lep", "regtest-v6-$type")
        }, at)

    internal fun checkMessage(rumor: NostrEnvelope, author: String, type: String, body: String) {
        require(rumor.sig.isNullOrEmpty())
        require(rumor.copy(sig = "", relayUrl = null) == message(author, type, body, rumor.createdAt))
    }
}

/** Hash of the signed parent is a wallet-side commitment; never send broadcastable parent bytes. */
@Serializable
data class FundingCommitment(val txid: String, val vout: Int, val signedHash: String) {
    init {
        require(hex32v6.matches(txid) && vout >= 0 && hex32v6.matches(signedHash))
    }
}

internal expect fun Preauthorization.keySpend(): TraderSpend
internal expect fun Preauthorization.matchesParent(parent: ByteArray, unsigned: Boolean = false): Boolean

/** Never include a witness, scriptSig, secret nonce, or local approval decision. */
@Serializable
data class FundingSetup(val funding: FundingCommitment, val attempt: String, val skeleton: String) {
    fun plan(terms: PreauthorizedEscrow) = Preauthorization(terms, funding, attempt).also { plan ->
        require(skeleton.length in 2..10_000)
        val bytes = skeleton.hexToByteArray()
        require(bytes.toHexString() == skeleton)
        require(sha256(sha256(bytes)).reversedArray().toHexString() == funding.txid)
        require(plan.matchesParent(bytes, unsigned = true))
    }
}
internal expect fun Preauthorization.publicNonce(role: Int, seed: ByteArray): String
internal expect fun Preauthorization.signPart(role: Int, seed: ByteArray, key: PrivateKey, nonces: List<String>): String
internal expect fun Preauthorization.verifyPart(role: Int, signature: String, nonces: List<String>): Boolean
internal expect fun Preauthorization.combine(nonces: List<String>, signatures: List<String>): String

/** All incoming envelopes here must be authenticated inner NIP-17 rumors. */
class Preauthorization(val terms: PreauthorizedEscrow, val funding: FundingCommitment, val attempt: String) {
    init {
        require(hex32v6.matches(attempt))
    }

    val contract = terms.contract()
    internal val keys = listOf(contract.buyerKey, contract.sellerKey, contract.mediatorKey)
    val spend = keySpend()
    private val body = "$attempt:${Json.encodeToString(funding)}"
    private val context = sha256("${terms.id}:$body:${spend.sighash}".encodeToByteArray()).toHexString()

    fun proposal() = terms.message(terms.initiator, "funding", body)
    fun checkProposal(rumor: NostrEnvelope) = terms.checkMessage(rumor, terms.initiator, "funding", body)

    fun setup(skeleton: String): NostrEnvelope {
        val setup = FundingSetup(funding, attempt, skeleton)
        setup.plan(terms)
        return terms.message(terms.initiator, "setup", Json.encodeToString(setup))
    }

    fun checkNonce(message: NostrEnvelope, author: String) {
        require(author in terms.members && message.content.length == 197)
        val value = message.content.substringAfter(':')
        terms.checkMessage(message, author, "nonce", "$context:$value")
        validatePublicNonce(value)
    }

    private fun role(account: String) = terms.members.indexOf(account).also { require(it >= 0) }
    fun prepare(account: String) = OneTimeNonce(role(account))

    /** Device-local handle. Only message may leave the process. Close on cancellation or replacement. */
    inner class OneTimeNonce internal constructor(internal val index: Int) : AutoCloseable {
        private val seed = SecureRNG.nextBytes(SEED_SIZE)
        private val retired = Mutex()
        val message: NostrEnvelope

        init {
            try {
                val value = publicNonce(index, seed)
                validatePublicNonce(value)
                message = terms.message(terms.members[index], "nonce", "$context:$value")
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }

        override fun close() {
            if (retired.tryLock()) seed.fill(0)
        }

        internal fun requireLive(expected: String) {
            check(!retired.isLocked && message.content == expected)
        }

        internal fun consume(key: PrivateKey, nonces: List<String>): String {
            check(retired.tryLock()) { "Signing round retired" }
            try {
                return signPart(index, seed, key, nonces)
            } finally {
                seed.fill(0)
            }
        }
    }

    fun round(messages: List<NostrEnvelope>): Round {
        require(messages.size == 3)
        val nonces = terms.members.map { member ->
            val message = messages.single { it.pubkey == member }
            checkNonce(message, member)
            message.content.substringAfter(':')
        }
        require(nonces.distinct().size == 3)
        return Round(nonces)
    }

    private fun checkCoin(coin: FundingCoin) {
        require(coin.network == "regtest" && coin.txid == funding.txid && coin.index == funding.vout)
        require(coin.confirmations in 1..coin.tip && coin.sats == terms.sats && coin.script == contract.scriptPubKey)
    }

    inner class Round internal constructor(private val nonces: List<String>) {
        private val roundId = sha256((context + nonces.joinToString("")).encodeToByteArray()).toHexString()

        private fun requireLive(index: Int, nonce: OneTimeNonce) {
            require(nonce.index == index)
            nonce.requireLive("$context:${nonces[index]}")
        }

        private fun sign(
            index: Int, identity: PrivateKey, nonce: OneTimeNonce, approved: TraderSpend
        ): String {
            require(approved == spend && role(identity.xOnlyPublicKey().value.toHexString()) == index)
            requireLive(index, nonce)
            val label = listOf("buyer", "seller", "operator")[index]
            val child = tweakedPrivateKey(identity, orderTweak(terms.id, label))
            try {
                require(child.publicKey().value.toHexString() == keys[index])
                return nonce.consume(child, nonces).also { check(verifyPart(index, it, nonces)) }
            } finally {
                child.value.fill(0)
            }
        }

        fun authorize(identity: PrivateKey, nonce: OneTimeNonce, approved: TraderSpend): NostrEnvelope {
            val signature = sign(MEDIATOR_INDEX, identity, nonce, approved)
            return terms.message(terms.mediator, "authorization", "$roundId:$signature")
        }

        private fun readPart(rumor: NostrEnvelope, index: Int, type: String, reference: String): String {
            require(rumor.content.length == 129)
            val part = rumor.content.substringAfter(':')
            terms.checkMessage(rumor, terms.members[index], type, "$reference:$part")
            require(hex32v6.matches(part) && verifyPart(index, part, nonces))
            return part
        }

        fun verifyAuthorization(rumor: NostrEnvelope) {
            readPart(rumor, MEDIATOR_INDEX, "authorization", roundId)
        }

        /** Acknowledges saved public evidence and current readiness, not durable nonce storage. */
        fun saved(nonce: OneTimeNonce, authorization: NostrEnvelope): NostrEnvelope {
            require(nonce.index != MEDIATOR_INDEX)
            requireLive(nonce.index, nonce)
            verifyAuthorization(authorization)
            return terms.message(terms.members[nonce.index], "saved", authorization.id)
        }

        fun checkFunding(nonce: OneTimeNonce, parent: ByteArray, authorization: NostrEnvelope, receipts: List<NostrEnvelope>) {
            requireLive(INITIATOR_INDEX, nonce)
            require(sha256(parent).toHexString() == funding.signedHash && matchesParent(parent))
            verifyAuthorization(authorization)
            require(receipts.size == 2)
            for (member in terms.members.take(2)) {
                terms.checkMessage(receipts.single { it.pubkey == member }, member, "saved", authorization.id)
            }
        }

        fun fulfill(
            identity: PrivateKey, nonce: OneTimeNonce, approved: TraderSpend,
            coin: FundingCoin, authorization: NostrEnvelope
        ): NostrEnvelope {
            checkCoin(coin)
            verifyAuthorization(authorization)
            val part = sign(COUNTERPARTY_INDEX, identity, nonce, approved)
            return terms.message(terms.counterparty, "fulfillment", "${authorization.id}:$part")
        }

        fun release(
            identity: PrivateKey, nonce: OneTimeNonce, approved: TraderSpend,
            coin: FundingCoin, authorization: NostrEnvelope, fulfillment: NostrEnvelope
        ): String {
            checkCoin(coin)
            val mediator = readPart(authorization, MEDIATOR_INDEX, "authorization", roundId)
            val seller = readPart(fulfillment, COUNTERPARTY_INDEX, "fulfillment", authorization.id)
            val buyer = sign(INITIATOR_INDEX, identity, nonce, approved)
            val signature = combine(nonces, listOf(buyer, seller, mediator))
            check(verifyHashSignatureSchnorr(spend.sighash.hexToByteArray(), signature.hexToByteArray(),
                contract.outputKey.hexToByteArray()))
            val tx = spend.unsignedTx
            return tx.take(8) + "0001" + tx.drop(8).dropLast(8) + "0140$signature" + tx.takeLast(8)
        }
    }
}
