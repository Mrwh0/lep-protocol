package com.localpleb.shared.escrow

/** Public preview of a new commitment. Never reinterpret a previously funded deposit. */
class ThreeLeafRegtest(initiatorKey: String, counterpartyKey: String, mediatorKey: String) {
    private val tree = RegtestEscrow(initiatorKey, counterpartyKey, mediatorKey, DEMO_DELAY,
        BitcoinNetwork.REGTEST, threeLeaf = true)
    val internalKey = tree.internalKey
    val disputeBlocks = tree.disputeBlocks
    val cooperativeScript = checkNotNull(tree.cooperativeScript)
    val cooperativeHash = checkNotNull(tree.cooperativeHash)
    val merkleRoot = tree.merkleRoot
    val scriptPubKey = tree.scriptPubKey
    val address = tree.address
    val cooperativeControlBlock = checkNotNull(tree.cooperativeControlBlock)
    fun disputeScript(path: Fallback) = tree.script(path)
    fun disputeControlBlock(path: Fallback) = tree.controlBlock(path)
}
