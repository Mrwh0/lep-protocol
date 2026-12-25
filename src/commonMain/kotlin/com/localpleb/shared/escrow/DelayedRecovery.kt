package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.tweakedPrivateKey
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.crypto.verifyHashSignatureSchnorr
import com.localpleb.shared.nostr.EventFactory
import com.localpleb.shared.nostr.models.NostrEnvelope
import com.localpleb.shared.nostr.nip17.CHAT_MESSAGE

internal expect fun Preauthorization.delayedSpend(): TraderSpend

/** Independent BIP-340 signatures, never MuSig nonces. Preserve the reviewed outputs and mining fee. */
class DelayedRecovery(private val plan: Preauthorization) {
    val spend = plan.delayedSpend()
    private val traders = plan.terms.members.take(2)
    private val reference = "${plan.terms.id}:${spend.txid}:"

    fun checkFunding(coin: FundingCoin) {
        require(coin.network == "regtest" && coin.txid == plan.funding.txid && coin.index == plan.funding.vout)
        require(coin.script == plan.contract.scriptPubKey && coin.sats == plan.terms.sats)
        require(coin.confirmations in V6_RECOVERY_BLOCKS..coin.tip)
    }

    private fun message(author: String, signature: String, at: Long? = null) =
        EventFactory.createUnsignedEvent(author, CHAT_MESSAGE, reference + signature, {
            traders.forEach { p(it) }
            e(plan.terms.id)
            raw("lep", "regtest-v6-recovery")
        }, at)

    fun sign(identity: PrivateKey, coin: FundingCoin, approved: TraderSpend): NostrEnvelope {
        checkFunding(coin)
        require(approved == spend)
        val author = identity.xOnlyPublicKey().value.toHexString()
        val index = traders.indexOf(author)
        require(index >= 0)
        val child = tweakedPrivateKey(identity, orderTweak(plan.terms.id, if (index == 0) "buyer" else "seller"))
        return try {
            check(child.publicKey().value.toHexString() == plan.keys[index])
            message(author, signHashSchnorr(spend.sighash.hexToByteArray(), child).toHexString())
        } finally {
            child.value.fill(0)
        }
    }

    /** Call with an authenticated NIP-17 inner rumor. */
    fun verify(rumor: NostrEnvelope, author: String) {
        val index = traders.indexOf(author)
        require(index >= 0 && rumor.sig.isNullOrEmpty() && rumor.content.length == reference.length + 128)
        val signature = rumor.content.takeLast(128)
        require(rumor.copy(sig = "", relayUrl = null) == message(author, signature, rumor.createdAt))
        require(verifyHashSignatureSchnorr(spend.sighash.hexToByteArray(), signature.hexToByteArray(),
            plan.keys[index].drop(2).hexToByteArray()))
    }

    fun assemble(coin: FundingCoin, first: NostrEnvelope, second: NostrEnvelope): String {
        checkFunding(coin)
        verify(first, traders[0])
        verify(second, traders[1])
        val script = checkNotNull(plan.contract.cooperativeScript)
        val proof = checkNotNull(plan.contract.cooperativeControlBlock)
        check(script.length == 146 && proof.length == 130)
        val tx = spend.unsignedTx
        // One witness: counterparty, initiator, 73-byte CSV tapscript, 65-byte control block.
        return tx.take(8) + "0001" + tx.drop(8).dropLast(8) +
            "0440${second.content.takeLast(128)}40${first.content.takeLast(128)}49${script}41$proof" + tx.takeLast(8)
    }
}
