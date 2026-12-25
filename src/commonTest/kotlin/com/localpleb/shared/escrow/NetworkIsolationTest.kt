package com.localpleb.shared.escrow

import com.localpleb.shared.bitcoin.keyPathVbytes
import com.localpleb.shared.bitcoin.taprootScript
import com.localpleb.shared.chain.ChainIdentity
import com.localpleb.shared.crypto.generateRandomKeyPair
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals

class NetworkIsolationTest {
    @Test
    fun chainFamilySeparatesIdenticalLocalNames() {
        val bitcoin = BitcoinNetwork.REGTEST
        val other = object : ChainIdentity {
            override val family = "elements"
            override val id = bitcoin.id
            override val coreChain = bitcoin.coreChain
            override val genesis = bitcoin.genesis
        }
        assertNotEquals(bitcoin.scoped("wallet"), other.scoped("wallet"))
        assertEquals(111L, keyPathVbytes(1, 1))
        assertEquals(154L, keyPathVbytes(1, 2))
        assertFails { keyPathVbytes(253, 1) }
    }

    @Test
    fun samePrefixIsNotTheSameChain() {
        val three = BitcoinNetwork.TESTNET3
        val four = BitcoinNetwork.TESTNET4
        assertEquals(three.hrp, four.hrp)
        three.verifyCore("test", three.genesis)
        assertFails { three.verifyCore("test", four.genesis) }
        assertFails { three.verifyCore("testnet4", three.genesis) }
        BitcoinNetwork.REGTEST.requireSigning()
        three.requireSigning()
        for (network in listOf(four, BitcoinNetwork.MAINNET)) {
            assertFails { network.requireSigning() }
        }
    }

    @Test
    fun identicalTermsAndParticipantsHaveIndependentReferencesAndScripts() {
        val identities = List(3) { generateRandomKeyPair().first }
        val members = identities.map { it.xOnlyPublicKey().value.toHexString() }
        val reference = "12".repeat(32)
        val tag = "ab".repeat(32)
        val old = """{"orderId":"$tag","reference":"$reference","refund":false}"""
        val legacy = Json.decodeFromString<SettlementKey>(old)
        assertEquals(old, Json.encodeToString(legacy))
        assertEquals(BitcoinNetwork.REGTEST, legacy.network)
        val networks = BitcoinNetwork.entries
        val contracts = networks.map { agentContract(reference, members, it) }
        for (contract in contracts) {
            assertEquals(contract.scriptPubKey, contract.network.taprootScript(contract.address).toHexString())
        }
        assertEquals(networks.size, contracts.map { it.scriptPubKey }.distinct().size)
        assertEquals(networks.size, networks.map { initialKeyReference("same", tag, it) }.distinct().size)
        for (key in listOf(legacy, legacy.copy(refund = true), legacy.copy(mediatorFee = true))) {
            val addresses = networks.map { key.copy(network = it).address(members.first()) }
            assertEquals(networks.size, addresses.distinct().size)
            assertNotEquals(addresses[1].substringAfter('1'), addresses[2].substringAfter('1'))
            assertFails { key.copy(network = BitcoinNetwork.TESTNET4).recover(identities.first()) }
        }
    }
}
