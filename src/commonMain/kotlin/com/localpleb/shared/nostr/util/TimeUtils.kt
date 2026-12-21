package com.localpleb.shared.nostr.util

import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

/** A random Unix timestamp up to 2 days in the past (NIP-17 timestamp fuzzing). */
fun randomTimeUpTo2DaysInThePast(): Long {
    val now = Clock.System.now().epochSeconds
    val offset = Random.nextLong(2.days.inWholeSeconds)
    return now - offset
}
