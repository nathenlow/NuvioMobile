package com.nuvio.app.features.profiles

import kotlin.random.Random
import kotlinx.serialization.Serializable

@Serializable
internal data class CachedProfilePinPayload(
    val salt: String,
    val digest: String,
    val profileUpdatedAt: String = "",
    val failedAttempts: Int = 0,
    val lockedUntilEpochMs: Long = 0L,
)

/** How long to refuse after [failedAttempts] wrong PINs in a row: nothing at first, then 30 s, doubled to an hour. */
internal fun offlinePinDelayMs(failedAttempts: Int): Long {
    val excess = failedAttempts - OFFLINE_PIN_FREE_ATTEMPTS
    if (excess < 0) return 0L
    return (30_000L shl excess.coerceAtMost(7)).coerceAtMost(60L * 60L * 1_000L)
}

private const val OFFLINE_PIN_FREE_ATTEMPTS = 5

internal fun generateProfilePinSalt(): String {
    val first = Random.nextLong().toULong().toString(16)
    val second = Random.nextLong().toULong().toString(16)
    return "$first$second"
}

internal fun hashProfilePin(profileIndex: Int, salt: String, pin: String): String =
    ProfilePinCrypto.sha256Hex("profile:$profileIndex:$salt:$pin")