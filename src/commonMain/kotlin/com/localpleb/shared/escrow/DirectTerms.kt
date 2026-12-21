package com.localpleb.shared.escrow

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

internal const val DIRECT_INIT = "localpleb-escrow-direct-v3"
internal const val DIRECT_VERSION = "1"
const val ORDER_PREFIX = 8
const val MAX_TERMS_LENGTH = 1000
val directAmounts = (MEDIATION_FEE + P2TR_DUST)..MAX_EXACT_SATS

internal data class DirectTerms(val sats: Long, val description: String) {
    init {
        require(sats in directAmounts)
        require(description.isNotBlank() && description.length <= MAX_TERMS_LENGTH)
        require(description == description.trim() && '\u0000' !in description)
    }

    fun content(members: List<String>) = initContent(members, sats, description)

    companion object {
        fun read(content: String): DirectTerms {
            val fields = Json.parseToJsonElement(content).jsonObject
            return DirectTerms(fields.getValue("Amount").jsonPrimitive.long,
                fields.getValue("Description").jsonPrimitive.content)
        }
    }
}
