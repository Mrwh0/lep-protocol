package com.localpleb.shared.escrow

import com.localpleb.shared.nostr.models.NostrEnvelope
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/** Run with only the previous LEP jar and its dependencies, not the current main classes. */
object PreviousReleaseReader {
    @JvmStatic
    fun main(args: Array<String>) {
        val source = OrderRequest::class.java.protectionDomain.codeSource.location
        check(source.path.endsWith("/lep-protocol-jvm-0.1.0-regtest.24.jar"))
        fun history(version: Int) = Json.decodeFromString<List<NostrEnvelope>>(
            Files.readString(Path.of("build", "wire-$version.json")))
        val old = history(6)
        val order = OrderRequest.parse(old.first(), old[1].pubkey)
        val replies = old.filter(OrderRequest::isUpdate).map(order::readReply)
        check(replies.map { it.revision } == (1L..6L).toList())
        check(replies.last().phase == EscrowPhase.COMPLETED)
        val funded = replies[2]
        val plan = order.fundingPlan(funded, old[3])
        val packet = order.readPacket(old[4], plan)
        // This executable runs against regtest.24, before verifySeller was renamed.
        SigningPacket::class.java.getMethod("verifySeller", OrderRequest::class.java,
            RegtestReceipt::class.java, SigningPacket::class.java)
            .invoke(packet, order, checkNotNull(funded.receipt), order.initialOffer(plan))
        val proof = checkNotNull(replies[3].validation)
        check(proof.reference == old[4].id)
        checkNotNull(SignedRelease.parse(old[6].content)).verify(order, old[6], plan, proof)
        val fresh = history(7)
        check(!OrderRequest.isRequest(fresh.first()))
        check(runCatching { OrderRequest.parse(fresh.first(), fresh[1].pubkey) }.isFailure)
        check(fresh.none(OrderRequest::isUpdate))
        check(SigningPacket.parse(fresh[4].content) == null && SignedRelease.parse(fresh[6].content) == null)
        println("regtest.24 verified the new v6 payout and rejected v7")
    }
}
