package com.localpleb.shared.escrow

import com.localpleb.shared.bitcoin.outputAddress
import com.localpleb.shared.crypto.Taproot
import com.localpleb.shared.crypto.secp.PublicKey
import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.util.taggedHash

private const val COMPRESSED_HEX_LENGTH = 66
private const val PREFIX_LENGTH = 2
private const val MAX_CSV_BLOCKS = 65535
private const val TAPSCRIPT = 0xc0
private const val SMALL_INT_MAX = 16
private const val OP_RESERVED = 0x50
private const val SIGN_BIT = 0x80
private const val BYTE_MASK = 0xff

internal expect fun aggregateEscrowKeys(buyer: String, seller: String): String
internal expect fun aggregateThreeKeys(buyer: String, seller: String, mediator: String): String

enum class Fallback { BUYER_MEDIATED, SELLER_MEDIATED }

/** Public regtest fixture. Keys are ordered compressed SEC public keys, not Nostr identities. */
class RegtestEscrow internal constructor(
    buyer: String, seller: String, mediator: String, val disputeBlocks: Int, val network: BitcoinNetwork,
    threeLeaf: Boolean = false, internal val preauthorized: Boolean = false
) {
    constructor(buyer: String, seller: String, mediator: String, disputeBlocks: Int) :
        this(buyer, seller, mediator, disputeBlocks, BitcoinNetwork.REGTEST)
    val buyerKey = checkedKey(buyer)
    val sellerKey = checkedKey(seller)
    val mediatorKey = checkedKey(mediator)

    init {
        require(disputeBlocks in 1..MAX_CSV_BLOCKS)
        require(!threeLeaf || (disputeBlocks == DEMO_DELAY &&
            (network == BitcoinNetwork.REGTEST || network == BitcoinNetwork.TESTNET3 && preauthorized)))
        require(!preauthorized || threeLeaf)
        // Opposite point parities represent the same x-only tapscript authority.
        val roles = listOf(buyerKey, sellerKey, mediatorKey)
        require(roles.distinctBy { it.drop(PREFIX_LENGTH) }.size == roles.size) { "Duplicate escrow role key" }
    }

    val internalKey = if (preauthorized) aggregateThreeKeys(buyerKey, sellerKey, mediatorKey)
        else aggregateEscrowKeys(buyerKey, sellerKey)
    private val leaves = Fallback.entries.associateWith { path -> shortTapLeaf(script(path)) }
    private val disputeRoot = tapBranch(leafHash(Fallback.BUYER_MEDIATED), leafHash(Fallback.SELLER_MEDIATED))
    private val delay = if (preauthorized) "${pushDelay(V6_RECOVERY_BLOCKS)}b275" else ""
    val cooperativeScript = if (threeLeaf) "${delay}20${buyerKey.drop(2)}ad20${sellerKey.drop(2)}ac" else null
    val cooperativeHash = cooperativeScript?.let(::shortTapLeaf)
    val merkleRoot = cooperativeHash?.let { tapBranch(it, disputeRoot) } ?: disputeRoot
    private val output = Taproot.tweakPublicKey(
        XonlyPublicKey(internalKey.hexToByteArray()), merkleRoot.hexToByteArray()
    )
    val outputKey = output.first.value.toHexString()
    val oddParity = output.second
    val scriptPubKey = "5120$outputKey"
    val address = network.outputAddress(output.first.value)
    private val prefix = (if (oddParity) "c1" else "c0") + internalKey
    val cooperativeControlBlock = cooperativeHash?.let { prefix + disputeRoot }

    /** <delay> CSV DROP <party> CHECKSIGVERIFY <mediator> CHECKSIG. */
    fun script(path: Fallback): String {
        val partyX = when (path) {
            Fallback.BUYER_MEDIATED -> buyerKey
            Fallback.SELLER_MEDIATED -> sellerKey
        }.drop(PREFIX_LENGTH)
        val mediatorX = mediatorKey.drop(PREFIX_LENGTH)
        return "${pushDelay(disputeBlocks)}b27520${partyX}ad20${mediatorX}ac"
    }

    fun leafHash(path: Fallback): String = leaves.getValue(path)

    fun controlBlock(path: Fallback): String {
        val proof = when (path) {
            Fallback.BUYER_MEDIATED -> leafHash(Fallback.SELLER_MEDIATED)
            Fallback.SELLER_MEDIATED -> leafHash(Fallback.BUYER_MEDIATED)
        }
        return prefix + proof + cooperativeHash.orEmpty()
    }
}

private fun checkedKey(hex: String): String {
    require(hex.length == COMPRESSED_HEX_LENGTH && (hex.startsWith("02") || hex.startsWith("03")))
    val bytes = hex.hexToByteArray()
    PublicKey(bytes).xOnly() // Reject invalid field elements and points before aggregation.
    return bytes.toHexString()
}

private const val COMPACT_SIZE_MARKER = 0xfd
private const val HASH_HEX_LENGTH = 64

internal fun shortTapLeaf(scriptHex: String): String {
    val script = scriptHex.hexToByteArray()
    require(script.size < COMPACT_SIZE_MARKER) { "Expected one-byte CompactSize" }
    return taggedHash("TapLeaf", byteArrayOf(TAPSCRIPT.toByte(), script.size.toByte()) + script).toHexString()
}

internal fun tapBranch(a: String, b: String): String {
    require(a.length == HASH_HEX_LENGTH && b.length == HASH_HEX_LENGTH)
    val ordered = listOf(a.lowercase(), b.lowercase()).sorted()
    return taggedHash("TapBranch", ordered.joinToString("").hexToByteArray()).toHexString()
}

private fun pushDelay(blocks: Int): String {
    if (blocks <= SMALL_INT_MAX) return (OP_RESERVED + blocks).toByte().toHexString()
    // Minimal positive, little-endian CScriptNum, including a sign byte if needed.
    val data = mutableListOf<Byte>()
    var remaining = blocks
    while (remaining > 0) {
        data.add((remaining and BYTE_MASK).toByte())
        remaining = remaining ushr Byte.SIZE_BITS
    }
    if (data.last().toInt() and SIGN_BIT != 0) data.add(0)
    return (byteArrayOf(data.size.toByte()) + data.toByteArray()).toHexString()
}
