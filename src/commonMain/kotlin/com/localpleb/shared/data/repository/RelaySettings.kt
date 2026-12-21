package com.localpleb.shared.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable

const val LOCAL_RELAY = "ws://127.0.0.1:7777"
const val MIN_TIMEOUT = 1_000L
const val MAX_TIMEOUT = 60_000L
private const val DEFAULT_TIMEOUT = 10_000L
private const val MAX_PORT = 65535
private const val MAX_URL_LENGTH = 512
private const val MAX_RELAYS = 10
private val remote = Regex(
    """wss://((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63})(?::([0-9]{1,5}))?(/[^\s\\?#]*)?"""
)

fun remoteRelay(input: String): String? {
    val url = input.trim()
    if (!url.startsWith("wss://", ignoreCase = true) || url.length > MAX_URL_LENGTH) return null
    val address = url.substringAfter("://")
    val authority = address.substringBefore('/')
    val path = address.removePrefix(authority).takeUnless { it == "/" }.orEmpty()
    return remote.matchEntire("wss://${authority.lowercase()}$path")?.let { match ->
        val port = match.groupValues[2].ifEmpty { "443" }.toInt()
        if (port !in 1..MAX_PORT) null else {
            val suffix = if (port == HTTPS_PORT) "" else ":$port"
            "wss://${match.groupValues[1]}$suffix$path"
        }
    }
}

private const val HTTPS_PORT = 443

@Serializable
data class RelayConfig(
    val local: Boolean = true,
    // Restore these defaults after public testing is enabled:
    // listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.snort.social")
    val publicUrls: List<String> = emptyList(),
    val timeoutMs: Long = DEFAULT_TIMEOUT
) {
    init {
        require(local || publicUrls.isNotEmpty())
        require(publicUrls.size <= MAX_RELAYS && publicUrls.distinct().size == publicUrls.size)
        require(publicUrls.all { remoteRelay(it) == it })
        require(timeoutMs in MIN_TIMEOUT..MAX_TIMEOUT)
    }

    val urls get() = if (local) listOf(LOCAL_RELAY) else publicUrls
}

private val selected = MutableStateFlow(RelayConfig())
fun selectRelayConfig(config: RelayConfig) {
    selected.value = config
}
val relayConfig get() = selected.value
val defaultRelays get() = relayConfig.urls
val localRelayMode get() = relayConfig.local

/** Standalone mediator processes never load client preferences. */
fun useLocalTestRelay() {
    selected.value = RelayConfig()
}
