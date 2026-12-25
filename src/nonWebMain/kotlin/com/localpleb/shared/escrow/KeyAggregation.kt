package com.localpleb.shared.escrow

import fr.acinq.bitcoin.PublicKey
import fr.acinq.bitcoin.crypto.musig2.Musig2

internal actual fun aggregateEscrowKeys(buyer: String, seller: String): String =
    Musig2.aggregateKeys(listOf(PublicKey.fromHex(buyer), PublicKey.fromHex(seller))).value.toByteArray().toHexString()

internal actual fun aggregateThreeKeys(buyer: String, seller: String, mediator: String): String =
    Musig2.aggregateKeys(listOf(buyer, seller, mediator).map { PublicKey.fromHex(it) }).value.toHex()
