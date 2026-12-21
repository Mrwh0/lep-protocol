package com.localpleb.shared.crypto

import com.localpleb.shared.crypto.secp.PrivateKey
import com.localpleb.shared.crypto.secp.internalScalarOf
import com.localpleb.shared.crypto.secp.tweakedPrivateKey
import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.util.Bech32
import com.localpleb.shared.crypto.util.taggedHash

/**
 * Key-path Taproot (BIP-341) + segwit address encoding (BIP-173/350),
 * pure Kotlin — runs on every KMP target including wasmJs.
 *
 * The regtest tree and MuSig2 integration live separately in the escrow package.
 */
object Taproot {
    private const val MAX_WITNESS_VERSION = 16
    private const val MAX_PROGRAM_BYTES = 40
    private const val P2WPKH_BYTES = 20
    private const val P2WSH_BYTES = 32


    enum class Network(val hrp: String) {
        MAINNET("bc"), TESTNET("tb"), SIGNET("tb"), REGTEST("bcrt")
    }

    /** TapTweak tagged hash over (internalPub || merkleRoot?). */
    fun tapTweakHash(internalPubKey: ByteArray, merkleRoot: ByteArray? = null): ByteArray =
        taggedHash("TapTweak", internalPubKey + (merkleRoot ?: ByteArray(0)))

    /**
     * BIP-341 output key: Q = P + t·G where t = TapTweak(x(P) || merkleRoot).
     * With merkleRoot=null this is the BIP-86 key-path-only commitment.
     * @return (output x-only key, odd-Y parity flag)
     */
    fun tweakPublicKey(internalPubKey: XonlyPublicKey, merkleRoot: ByteArray? = null): Pair<XonlyPublicKey, Boolean> {
        val tweak = internalScalarOf(tapTweakHash(internalPubKey.value, merkleRoot))
        val q = com.localpleb.shared.crypto.secp.tweakedPoint(internalPubKey, tweak)
        return XonlyPublicKey(q.first) to q.second
    }

    /**
     * Tweaked private key for spending: q = (P has odd Y ? n - d : d) + t mod n.
     */
    fun tweakPrivateKey(priv: PrivateKey, merkleRoot: ByteArray? = null): PrivateKey =
        tweakedPrivateKey(priv, tapTweakHash(priv.xOnlyPublicKey().value, merkleRoot))

    /**
     * P2TR segwit address (bech32m, witness v1) for the OUTPUT (tweaked) key.
     * Pass merkleRoot=null for BIP-86 key-path-only outputs.
     */
    fun p2trAddress(
        internalPubKey32: ByteArray,
        merkleRoot: ByteArray? = null,
        network: Network = Network.MAINNET
    ): String {
        val (outKey, _) = tweakPublicKey(XonlyPublicKey(internalPubKey32), merkleRoot)
        return encodeSegwitAddress(network.hrp, 1, outKey.value)
    }

    fun p2trAddress(
        internalPubKey: XonlyPublicKey,
        merkleRoot: ByteArray? = null,
        network: Network = Network.MAINNET
    ): String = p2trAddress(internalPubKey.value, merkleRoot, network)

    /** BIP-173/350 segwit address encoder (v0 → bech32, v1+ → bech32m). */
    fun encodeSegwitAddress(hrp: String, version: Int, program: ByteArray): String {
        require(version in 0..MAX_WITNESS_VERSION) { "invalid witness version $version" }
        require(program.size in 2..MAX_PROGRAM_BYTES) { "invalid witness program length ${program.size}" }
        if (version == 0) {
            require(program.size == P2WPKH_BYTES || program.size == P2WSH_BYTES) { "v0 program must be 20 or 32 bytes" }
        }
        val data = byteArrayOf(version.toByte()) + Bech32.eight2five(program)
        return Bech32.encode(hrp, data, if (version == 0) Bech32.Encoding.Bech32 else Bech32.Encoding.Bech32m)
    }
}
