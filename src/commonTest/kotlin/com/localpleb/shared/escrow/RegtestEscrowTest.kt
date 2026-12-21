package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.Taproot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

internal const val BUYER = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
internal const val SELLER = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
internal const val MEDIATOR = "02f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9"

class RegtestEscrowTest {
    @Test
    fun bip341WalletVectorWithTwoLeaves() {
        // bip-0341/wallet-test-vectors.json, scriptPubKey[4].
        val key = "f9f400803e683727b14f463836e1e78e1c64417638aa066919291a225f0e8dd8"
        val left = shortTapLeaf("2044b178d64c32c4a05cc4f4d1407268f764c940d20ce97abfd44db5c3592b72fdac")
        val right = shortTapLeaf("07546170726f6f74")
        val root = tapBranch(left, right)
        assertEquals("ab179431c28d3b68fb798957faf5497d69c883c6fb1e1cd9f81483d87bac90cc", root)
        assertEquals(
            "bc1pwl3s54fzmk0cjnpl3w9af39je7pv5ldg504x5guk2hpecpg2kgsqaqstjq",
            Taproot.p2trAddress(key.hexToByteArray(), root.hexToByteArray())
        )
    }

    @Test
    fun bip327KeyAggregationPreservesPointParity() {
        // BIP-327 key_agg_vectors.json [0, 7]. The backend must support this
        // pair even though the higher-level escrow role policy rejects it.
        val opposite = "03" + MEDIATOR.drop(2)
        assertEquals(
            "a886a992e178fb725fa308586018634d0936ae8cc27299675d90947ffce0b4a6",
            aggregateEscrowKeys(MEDIATOR, opposite)
        )
    }

    @Test
    fun disputeDelayUsesMinimalPositiveScriptNumbers() {
        val pushes = mapOf(1 to "51", 16 to "60", 17 to "0111", 128 to "028000", 65535 to "03ffff00")
        pushes.forEach { (blocks, push) ->
            val contract = RegtestEscrow(BUYER, SELLER, MEDIATOR, blocks)
            val script = "${push}b27520${BUYER.drop(2)}ad20${MEDIATOR.drop(2)}ac"
            assertEquals(script, contract.script(Fallback.BUYER_MEDIATED))
        }
    }

    @Test
    fun matchesCoreTaprootConstruct() {
        val contract = RegtestEscrow(BUYER, SELLER, MEDIATOR, 144)
        assertEquals("3b46d262d2f610e9038b44beabdfe97ab5a0feb89870acc2264edfb7f63ec2ec", contract.internalKey)
        assertEquals("ee3e6eee51f46f0e88137204c40cb1fdbbd4dc7a69d0af716278f34ec94186dd", contract.merkleRoot)
        assertEquals("1487fd193ec90cad2d0a338ff526ea7215f80d7f76771fe13137927f98d30de4", contract.outputKey)
        assertEquals("bcrt1pzjrl6xf7eyx26tg2xw8l2fh2wg2lsrtlwem3lcf3x7f8lxxnphjqwcpyrp", contract.address)
        assertFalse(contract.oddParity)
        val buyer = "336d592fe7aa81151ed432ccc8ffdaf7ed52d3cd993b3b071616a3299da79e22"
        val seller = "c98c9b36a2fb33014de12ae3b6248eca3e162156daf091c982e88531b9377cb5"
        assertEquals(buyer, contract.leafHash(Fallback.BUYER_MEDIATED))
        assertEquals(seller, contract.leafHash(Fallback.SELLER_MEDIATED))
        val prefix = "c0${contract.internalKey}"
        assertEquals(prefix + seller, contract.controlBlock(Fallback.BUYER_MEDIATED))
        assertEquals(prefix + buyer, contract.controlBlock(Fallback.SELLER_MEDIATED))
    }

    @Test
    fun rejectsAmbiguousRolesAndInvalidDelays() {
        for (key in listOf(BUYER, "03" + SELLER.drop(2), "02" + "ff".repeat(32), "04" + MEDIATOR.drop(2))) {
            assertFailsWith<IllegalArgumentException> { RegtestEscrow(BUYER, SELLER, key, 1) }
        }
        for (delay in listOf(0, -1, 65536)) {
            assertFailsWith<IllegalArgumentException> { RegtestEscrow(BUYER, SELLER, MEDIATOR, delay) }
        }
    }
}
