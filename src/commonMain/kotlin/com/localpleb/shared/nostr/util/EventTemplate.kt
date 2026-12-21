package com.localpleb.shared.nostr.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.encodeToJsonElement

/**
 * A Nostr event template — all fields that get signed, per NIP-01.
 */
data class EventTemplate(
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val createdAt: Long
) {
    /**
     * Canonical JSON for signing, per NIP-01:
     * [0, pubkey, created_at, kind, tags, content]
     */
    fun toCanonicalJson(pubkey: String): String = buildJsonArray {
        add(JsonPrimitive(0))
        add(JsonPrimitive(pubkey))
        add(JsonPrimitive(createdAt))
        add(JsonPrimitive(kind))
        add(Json.Default.encodeToJsonElement(tags))
        add(JsonPrimitive(content))
    }.toString()

    companion object {
        fun create(
            kind: Int,
            content: String = "",
            createdAt: Long,
            tagsBuilder: Tags.() -> Unit = {}
        ): EventTemplate = EventTemplate(
            kind = kind,
            tags = Tags().apply(tagsBuilder).build(),
            content = content,
            createdAt = createdAt
        )
    }
}
