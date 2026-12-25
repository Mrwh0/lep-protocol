package com.localpleb.shared.escrow

import com.localpleb.shared.crypto.secp.XonlyPublicKey
import com.localpleb.shared.crypto.secp.internalScalarOf
import com.localpleb.shared.crypto.secp.tweakedPoint
import kotlin.test.Test
import kotlin.test.assertEquals

class PublicTweakTest {
    @Test
    fun matchesLibsecpForPreviouslyInvalidAndIncorrectOutputs() {
        fun checkKey(input: String, tweak: String, expected: String) {
            val key = XonlyPublicKey(input.hexToByteArray())
            val (x, odd) = tweakedPoint(key, internalScalarOf(tweak.hexToByteArray()))
            assertEquals(expected, (if (odd) "03" else "02") + x.toHexString())
        }
        checkKey(
            "782104ee0eca5b594cc700fd45289515a78d055be5ed2aee76d0d81687628fce",
            "cfa524686f1f07b53939d8d77253fdb001e0984a2afb890c7cf3294dcbb5a2a2",
            "02473193741ba57f0a5d5a1d2473886b7e1e1d0620099b46ed865f86ed42e9d878"
        )
        checkKey(
            "f98e41edbf78b5167946fbdd22262abcb84e12c7a13fbcd9f0367fdfa4eef750",
            "737d8eb2b6b53d3a769a4b8472f9e962b18de01fa9a6492f41a8d45164a93668",
            "03d8b3b7f199b0180cfb330d67dcd477a25580e0aea14c7b47121cbe5cea203bd1"
        )
    }
}
