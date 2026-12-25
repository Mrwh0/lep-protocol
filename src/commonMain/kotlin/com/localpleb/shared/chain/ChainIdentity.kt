package com.localpleb.shared.chain

/** Storage and RPC identity only. No assumptions about assets, scripts or transaction format. */
interface ChainIdentity {
    val family: String
    val id: String
    val genesis: String
    val coreChain: String
    val domain: String get() = "$family:$id:$genesis"

    fun verifyCore(chain: String, blockZero: String) {
        require(chain == coreChain && blockZero == genesis) { "Unexpected chain for $family:$id" }
    }

    fun scoped(purpose: String): String = "LocalPleb/$domain/$purpose"
}
