package com.localpleb.shared.escrow

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals

class AgentContractTest {
    private val members = listOf(
        "e493dbf1c10d80f3581e4904930b1404cc6c13900ee0758474fa94abe8c4cd13",
        "fff97bd5755eeea420453a14355235d382f6472f8568a18b2f057a1460297556",
        "5cbdf0646e5db4eaa398f365f2ea7a0e3d419b7e0330e39ce92bddedcac4f9bc"
    )
    private val reference = "ab".repeat(32)

    @Test
    fun destinationsMatchIndependentlySpentRegtestOutputs() {
        val addresses = agentContract(reference, members).addresses(reference, members)
        assertEquals("bcrt1pkk6mudqlymfgqpk6h3s87urnka7gree9sf54wfsjkmpyskjx53gq8z0ywa", addresses.buyer)
        assertEquals("bcrt1pak2tsks9dsef9er3ms7tvx98kqlhvhulrxhuznt9c62f4v30glhqws9dg2", addresses.seller)
        val otherId = "ac".repeat(32)
        val other = agentContract(otherId, members).addresses(otherId, members)
        assertNotEquals(addresses.buyer, other.buyer)
        assertNotEquals(addresses.seller, other.seller)
    }

    @Test
    fun matchesPythonAgentSpendsIncludingCompressedParity() {
        val contract = agentContract(reference, members)
        assertEquals("03eb53199039fb88c6281b2e86481506a57aabb9d3ca9755d7cea462967e416a6d", contract.buyerKey)
        assertEquals("0274ae7448f10daf25d69f0ba633b7b13940b22f19dff845e4adaaf134b711bcbc", contract.sellerKey)
        assertEquals("03763391b8988fff430f1dfd0ffac888f31d779845d52b32164958e7764b4d2703", contract.mediatorKey)
        assertEquals("bcrt1pl5p4aknxf6jwy296l4a0g4l8y8ghccg2tydtttw9z3cv8uklgjsshwyqgs", contract.address)
        assertNotEquals(contract.address, agentContract("ac".repeat(32), members).address)
        assertNotEquals(contract.address, agentContract(reference, members.reversed()).address)
        assertFails { agentContract(reference, List(3) { members.first() }) }
    }
}
