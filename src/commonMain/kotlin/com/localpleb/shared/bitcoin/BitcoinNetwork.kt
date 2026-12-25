package com.localpleb.shared.bitcoin

import com.localpleb.shared.chain.ChainIdentity

/** Configured identity, never inferred from a relay, address or node response. */
enum class BitcoinNetwork(
    override val id: String, override val coreChain: String, val hrp: String, override val genesis: String
) : ChainIdentity {
    REGTEST("regtest", "regtest", "bcrt", "0f9188f13cb7b2c71f2a335e3a4fc328bf5beb436012afca590b1a11466e2206"),
    TESTNET3("testnet3", "test", "tb", "000000000933ea01ad0ee984209779baaec3ced90fa3f408719526f8d77f4943"),
    TESTNET4("testnet4", "testnet4", "tb", "00000000da84f2bafbbc53dee25a72ae507ff4914b867c565be350b0da8bf043"),
    MAINNET("mainnet", "main", "bc", "000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f");

    override val family get() = "bitcoin"

    fun requireSigning() {
        check(this == REGTEST || this == TESTNET3) { "Unsupported escrow network" }
    }

    // Preserve all previously issued regtest references, encrypted slots and nonce tombstones.
    override val domain get() = if (this == REGTEST) id else super.domain
    override fun scoped(purpose: String) = if (this == REGTEST) purpose else super.scoped(purpose)
}
