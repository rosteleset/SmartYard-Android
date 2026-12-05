package com.sesameware.smartyard_oem.ui.common.player

import android.net.Uri
import com.sesameware.data.prefs.PreferenceStorage
import java.security.MessageDigest

/** Permanent per-protocol failures for exact sources, until an explicit [clear]. */
object StreamFallbackCache {
    private var storage: PreferenceStorage? = null
    private val unsupported = mutableSetOf<String>()
    private val whepFailures = mutableSetOf<String>()

    @Synchronized
    fun init(storage: PreferenceStorage) {
        this.storage = storage
        // Attach can run repeatedly. Merge rather than resetting evidence or pending writes.
        unsupported.addAll(storage.failedLlHlsUris.orEmpty())
        whepFailures.addAll(storage.failedWhepUris.orEmpty())
        persist()
    }

    @Synchronized
    fun isFailed(uri: Uri): Boolean = key(uri) in unsupported

    @Synchronized
    fun markFailed(uri: Uri) {
        if (unsupported.add(key(uri))) persist()
    }

    // An in-flight/stale success must not undo permanent failure evidence.
    @Suppress("UNUSED_PARAMETER")
    fun markSuccess(uri: Uri) = Unit

    fun markWhepFirstFrameTimeout(uri: Uri) = markWhepFailed(uri)

    @Synchronized
    fun markWhepFailed(uri: Uri) {
        if (whepFailures.add(key(uri))) persist()
    }

    @Suppress("UNUSED_PARAMETER")
    fun markWhepSuccess(uri: Uri) = Unit

    @Synchronized
    fun isWhepFailed(uri: Uri): Boolean = key(uri) in whepFailures

    @Synchronized
    fun clear() {
        unsupported.clear()
        whepFailures.clear()
        persist()
    }

    // All accesses and read-modify-write operations share this singleton's monitor.
    private fun persist() {
        storage?.let {
            it.failedLlHlsUris = unsupported.toSet()
            it.failedWhepUris = whepFailures.toSet()
        }
    }

    internal fun key(uri: Uri): String {
        // Full URL, including port/query: never normalize away a camera identity or token.
        // Only the digest is persisted; raw credentials never enter preferences or logs.
        return MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
