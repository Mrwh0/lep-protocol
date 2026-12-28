package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.generateRandomKeyPair
import com.localpleb.shared.crypto.signHashSchnorr
import com.localpleb.shared.nostr.EventFactory
import fr.acinq.bitcoin.Transaction
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class AsyncV6CoreTest {
    private class Journal : NonceJournal {
        private val entries = mutableMapOf<String, ByteArray>()
        override suspend fun insert(binding: String, seed: ByteArray) {
            check(entries.putIfAbsent(binding, seed.copyOf()) == null)
        }
        override suspend fun take(binding: String) = checkNotNull(entries.remove(binding))
    }

    @Test
    fun disconnectedTraderRecoveryAfterCsv() = recovery(false)

    @Test
    fun compactTraderRecoveryAfterCsv() = recovery(true)

    private fun recovery(compact: Boolean) {
        assumeTrue(System.getenv("LOCALPLEB_CORE_TEST") == "1")
        val bin = Path.of(requireNotNull(System.getenv("BITCOIN_BIN")))
        val home = Files.createTempDirectory("async-v6-")
        val port = ServerSocket(0).use { it.localPort }
        val options = listOf("-regtest", "-datadir=$home", "-rpcport=$port")
        val node = ProcessBuilder(listOf(bin.resolve("bitcoind").toString()) + options +
            listOf("-networkactive=0", "-dnsseed=0", "-listen=0", "-fallbackfee=0.00002"))
            .redirectErrorStream(true).redirectOutput(home.resolve("node.log").toFile()).start()
        fun rpc(vararg args: String): String {
            check(node.isAlive)
            val process = ProcessBuilder(listOf(bin.resolve("bitcoin-cli").toString()) + options +
                listOf("-rpcconnect=127.0.0.1", "-rpcwait", "-rpcwaittimeout=15") + args).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            check(process.waitFor() == 0) { "Failed ${args.first()}" }
            return output.trim()
        }
        try {
            check(!Json.parseToJsonElement(rpc("getnetworkinfo")).jsonObject.getValue("networkactive").jsonPrimitive.boolean)
            rpc("createwallet", "disposable")
            val miner = rpc("getnewaddress")
            rpc("generatetoaddress", "101", miner)
            val keys = List(3) { generateRandomKeyPair().first }
            val members = keys.map { it.xOnlyPublicKey().value.toHexString() }
            val listing = EventFactory.createSignedEvent(members[1], 30018,
                """{"id":"speaker","stall_id":"s","name":"Speaker","currency":"SAT","price":100000}"""
            ) { signHashSchnorr(it, keys[1]) }
            fun draft() = OrderRequest.create(members[0], members[2], listing, agent = true)
            val a = Journal()
            val m = Journal()
            val order = runBlocking {
                a.initiateOrder(draft(), asyncV6 = true, compact = compact)
            }
            val mediator = OrderRequest.parse(order.rumor, members[2])
            runBlocking { m.prepareMediator(mediator) }
            val tree = checkNotNull(mediator.agentEscrow)
            assertEquals(checkNotNull(order.agentEscrow).address, tree.address)
            val funding = rpc("sendtoaddress", tree.address, "0.001")
            val bytes = rpc("getrawtransaction", funding).hexToByteArray()
            val index = Transaction.read(bytes).txOut.indexOfFirst { it.publicKeyScript.toHex() == tree.scriptPubKey }
            fun live(): FundingCoin {
                val utxo = Json.parseToJsonElement(rpc("gettxout", funding, "$index")).jsonObject
                return FundingCoin("regtest", funding, index, rpc("getblockcount").toInt(),
                    utxo.getValue("confirmations").jsonPrimitive.int,
                    utxo.getValue("scriptPubKey").jsonObject.getValue("hex").jsonPrimitive.content,
                    utxo.getValue("value").jsonPrimitive.content.toBigDecimal().movePointRight(8).longValueExact())
            }
            val pending = live()
            assertEquals(0, pending.confirmations)
            rpc("generatetoaddress", "1", miner)
            val receipt = RegtestReceipt(funding, index, 1, false, live().tip)
            val recovery = TraderFallback(order, receipt, false, live())
            rpc("generatetoaddress", "1006", miner)
            val early = live()
            assertEquals(1007, early.confirmations)
            assertFails { recovery.sign(keys[0], early, recovery.spend) }
            rpc("generatetoaddress", "1", miner)
            val mature = live()
            val signed = recovery.assemble(mature, recovery.sign(keys[0], mature, recovery.spend),
                recovery.sign(keys[1], mature, recovery.spend))
            val boundary = rpc("getbestblockhash")
            rpc("invalidateblock", boundary)
            val check = Json.parseToJsonElement(rpc("testmempoolaccept", """["$signed"]""")).jsonArray.single()
            assertTrue(!check.jsonObject.getValue("allowed").jsonPrimitive.boolean)
            rpc("reconsiderblock", boundary)
            val outputs = Transaction.read(signed).txOut
            assertEquals(listOf(recovery.fees.net, 1_000L), outputs.map { it.amount.sat })
            assertEquals(recovery.destination.p2trScript().toHexString(), outputs.first().publicKeyScript.toHex())
            assertEquals(checkNotNull(order.mediatorOutput).address.p2trScript().toHexString(),
                outputs.last().publicKeyScript.toHex())
            assertEquals(recovery.spend.txid, rpc("sendrawtransaction", signed))
            rpc("generatetoaddress", "1", miner)
            assertEquals(signed, rpc("getrawtransaction", recovery.spend.txid, "false", rpc("getbestblockhash")))
        } finally {
            node.destroy()
            check(node.waitFor(30, TimeUnit.SECONDS))
            home.toFile().deleteRecursively()
        }
    }
}
