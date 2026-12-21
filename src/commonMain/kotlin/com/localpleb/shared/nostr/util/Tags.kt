package com.localpleb.shared.nostr.util

/** Raw NIP-01 tag construction shared by the typed tag helpers. */
open class TagBuilder {
    protected val entries = mutableListOf<List<String>>()

    fun raw(key: String, value: String) {
        entries.add(listOf(key, value))
    }

    fun build(): List<List<String>> = entries
}

class Tags : TagBuilder() {
    fun t(value: String) {
        entries.add(listOf("t", value))
    }

    fun d(value: String) {
        entries.add(listOf("d", value))
    }

    fun name(value: String) {
        entries.add(listOf("name", value))
    }

    fun a(value: String) {
        entries.add(listOf("a", value))
    }

    fun e(eventId: String, relay: String? = null, marker: String? = null) {
        entries.add(listOfNotNull("e", eventId, relay, marker))
    }

    fun p(pubkey: String, relay: String? = null, petname: String? = null) {
        entries.add(listOfNotNull("p", pubkey, relay, petname))
    }

    fun r(url: String) {
        entries.add(listOf("r", url))
    }

    fun subject(subject: String) {
        entries.add(listOf("subject", subject))
    }

    fun k(kind: String) {
        entries.add(listOf("k", kind))
    }

    /** NIP-13 proof-of-work nonce tag. */
    fun nonce(counter: Long, difficulty: Int) {
        entries.add(listOf("nonce", counter.toString(), difficulty.toString()))
    }
}
