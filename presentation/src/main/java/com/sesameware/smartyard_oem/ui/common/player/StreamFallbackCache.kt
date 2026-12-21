package com.sesameware.smartyard_oem.ui.common.player

import android.net.Uri
import android.os.SystemClock
import com.sesameware.data.prefs.PreferenceStorage
import java.security.MessageDigest

/** Transient per-protocol cooldowns (60s) for exact sources, kept in memory only. */
object StreamFallbackCache {
    private const val COOLDOWN_MS = 60_000L

    internal var clockMs: () -> Long = { SystemClock.elapsedRealtime() }

    private val llHlsCooldowns = mutableMapOf<String, Long>()
    private val whepCooldowns = mutableMapOf<String, Long>()

    @Synchronized
    fun isFailed(uri: Uri): Boolean = isInCooldown(llHlsCooldowns, key(uri))

    @Synchronized
    fun markFailed(uri: Uri) {
        llHlsCooldowns[key(uri)] = clockMs() + COOLDOWN_MS
    }

    @Synchronized
    fun markSuccess(uri: Uri) {
        llHlsCooldowns.remove(key(uri))
    }

    fun markWhepFirstFrameTimeout(uri: Uri) = markWhepFailed(uri)

    @Synchronized
    fun markWhepFailed(uri: Uri) {
        whepCooldowns[key(uri)] = clockMs() + COOLDOWN_MS
    }

    @Synchronized
    fun markWhepSuccess(uri: Uri) {
        whepCooldowns.remove(key(uri))
    }

    @Synchronized
    fun isWhepFailed(uri: Uri): Boolean = isInCooldown(whepCooldowns, key(uri))

    @Synchronized
    fun clear() {
        llHlsCooldowns.clear()
        whepCooldowns.clear()
    }

    private fun isInCooldown(map: MutableMap<String, Long>, key: String): Boolean {
        val expiresAtMs = map[key] ?: return false
        if (clockMs() >= expiresAtMs) {
            map.remove(key)
            return false
        }
        return true
    }

    internal fun key(uri: Uri): String {
        // Full URL, including port/query: never normalize away a camera identity or token.
        return MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}