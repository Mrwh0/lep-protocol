package com.localpleb.shared.escrow.threeleaf

import com.localpleb.shared.escrow.BUYER
import com.localpleb.shared.escrow.Fallback
import com.localpleb.shared.escrow.MEDIATOR
import com.localpleb.shared.escrow.RegtestEscrow
import com.localpleb.shared.escrow.SELLER
import com.localpleb.shared.escrow.ThreeLeafRegtest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class ThreeLeafRegtestTest {
    @Test
    fun matchesBitcoinCoreThreeLeafTree() {
        // Bitcoin Core test_framework.script.taproot_construct: [traders, [initiator, counterparty]].
        val tree = ThreeLeafRegtest(BUYER, SELLER, MEDIATOR)
        val legacy = RegtestEscrow(BUYER, SELLER, MEDIATOR, 144)
        val prefix = "c13b46d262d2f610e9038b44beabdfe97ab5a0feb89870acc2264edfb7f63ec2ec"
        val traders = "df6587a7f3cf367a076047bc0e85893cabb6b1430f9e95ffc0003dad6593ba33"
        assertEquals(legacy.internalKey, tree.internalKey)
        assertNotEquals(legacy.address, tree.address)
        assertEquals("8ce74aaa6a3405b177f725317007cd5859dc0910b5111f548bdcb989da2dc335", tree.merkleRoot)
        assertEquals("51204b1261e761691c9060bdae3e06c211e09e7b17b1bc36c48acb464d1ac98d3dc6", tree.scriptPubKey)
        assertEquals("bcrt1pfvfxrempdywfqc9a4clqdss3uz08k9a3hsmvfzktgex34jvd8hrqv2n0ps", tree.address)
        assertEquals(traders, tree.cooperativeHash)
        assertEquals(prefix + legacy.merkleRoot, tree.cooperativeControlBlock)
        assertEquals(prefix + "c98c9b36a2fb33014de12ae3b6248eca3e162156daf091c982e88531b9377cb5" + traders,
            tree.disputeControlBlock(Fallback.BUYER_MEDIATED))
        assertEquals(prefix + "336d592fe7aa81151ed432ccc8ffdaf7ed52d3cd993b3b071616a3299da79e22" + traders,
            tree.disputeControlBlock(Fallback.SELLER_MEDIATED))
        for (path in Fallback.entries) assertEquals(legacy.script(path), tree.disputeScript(path))
    }

    @Test
    fun rejectsDuplicateAuthoritiesAndPreservesRoleOrder() {
        assertFailsWith<IllegalArgumentException> { ThreeLeafRegtest(BUYER, "03" + BUYER.drop(2), MEDIATOR) }
        assertFailsWith<IllegalArgumentException> { ThreeLeafRegtest(BUYER, SELLER, SELLER) }
        assertNotEquals(ThreeLeafRegtest(BUYER, SELLER, MEDIATOR).address,
            ThreeLeafRegtest(SELLER, BUYER, MEDIATOR).address)
    }
}
