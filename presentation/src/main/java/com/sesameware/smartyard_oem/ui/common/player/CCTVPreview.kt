package com.sesameware.smartyard_oem.ui.common.player

import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.signature.ObjectKey
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.model.response.CCTVData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TimeZone

/** Logical identity, never a one-use session URL. toString is safe for Glide diagnostics. */
class CCTVPreview(val camera: CCTVData, val timestampMs: Long? = null, val timeZone: String = "UTC") {
    val cacheKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        MessageDigest.getInstance("SHA-256").digest(
            "${camera.serverType}|${camera.id}|${camera.url.trim()}|${camera.token.trim()}|${camera.previewCacheTimestamp}|$timestampMs|$timeZone".toByteArray()
        ).joinToString("") { "%02x".format(it) }
    }
    override fun equals(other: Any?) = other is CCTVPreview && cacheKey == other.cacheKey
    override fun hashCode() = cacheKey.hashCode()
    override fun toString() = "CCTVPreview(camera=${camera.id}, timestampMs=$timestampMs, " +
        "timeZone=${TimeZone.getTimeZone(timeZone).id}, key=${cacheKey.take(12)})"
}

/** Resolution and byte download form one cancellable fetch; Glide caches by logical identity. */
class CCTVPreviewModelLoader(private val interactor: CCTVInteractor) : ModelLoader<CCTVPreview, ByteBuffer> {
    override fun handles(model: CCTVPreview) = true
    override fun buildLoadData(model: CCTVPreview, width: Int, height: Int, options: com.bumptech.glide.load.Options) =
        ModelLoader.LoadData(ObjectKey(model.cacheKey), object : DataFetcher<ByteBuffer> {
            private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            @Volatile private var stream: ByteBuffer? = null
            @Volatile private var started = System.nanoTime()
            private val identity = "camera=${model.camera.id} server=${model.camera.serverType} timestampMs=${model.timestampMs} " +
                "timeZone=${TimeZone.getTimeZone(model.timeZone).id} key=${model.cacheKey.take(12)}"
            private fun elapsedMs() = (System.nanoTime() - started) / 1_000_000
            override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in ByteBuffer>) {
                started = System.nanoTime()
                Timber.tag("CCTVPreview").d("FETCH start %s elapsedMs=%s size=%sx%s", identity, elapsedMs(), width, height)
                scope.launch {
                    var stage = "repository"
                    try {
                        val bytes = interactor.loadPreview(model.camera, model.timestampMs, model.timeZone)
                        val kind = when {
                            bytes.size >= 8 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp" -> "MP4"
                            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() -> "JPEG"
                            bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "PNG"
                            bytes.firstOrNull() == '<'.code.toByte() -> "XML/HTML"
                            bytes.firstOrNull() == '{'.code.toByte() -> "JSON"
                            else -> "UNKNOWN"
                        }
                        Timber.tag("CCTVPreview").d("FETCH received %s elapsedMs=%s bytes=%s kind=%s", identity, elapsedMs(), bytes.size, kind)
                        ensureActive()
                        stage = "delivery"
                        val input = ByteBuffer.wrap(bytes)
                        stream = input
                        ensureActive()
                        callback.onDataReady(input)
                        // Delivery to Glide is not confirmation that image decoding succeeded.
                        Timber.tag("CCTVPreview").d("FETCH delivered %s elapsedMs=%s bytes=%s kind=%s", identity, elapsedMs(), bytes.size, kind)
                    } catch (e: CancellationException) {
                        Timber.tag("CCTVPreview").d("FETCH cancelled stage=%s %s elapsedMs=%s", stage, identity, elapsedMs())
                        throw e
                    } catch (e: Exception) {
                        Timber.tag("CCTVPreview").w("FETCH failed stage=%s %s elapsedMs=%s active=%s %s", stage, identity, elapsedMs(), isActive, e.previewFailureSummary())
                        if (isActive) callback.onLoadFailed(java.io.IOException("Camera preview unavailable"))
                    }
                }
            }
            override fun cleanup() {
                Timber.tag("CCTVPreview").d("FETCH cleanup %s elapsedMs=%s hasBuffer=%s", identity, elapsedMs(), stream != null)
                scope.cancel()
                stream = null
            }
            override fun cancel() {
                Timber.tag("CCTVPreview").d("FETCH cancel requested %s elapsedMs=%s", identity, elapsedMs())
                scope.cancel()
            }
            override fun getDataClass() = ByteBuffer::class.java
            override fun getDataSource() = DataSource.REMOTE
        })

    class Factory(private val interactor: CCTVInteractor) : ModelLoaderFactory<CCTVPreview, ByteBuffer> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<CCTVPreview, ByteBuffer> =
            CCTVPreviewModelLoader(interactor)
        override fun teardown() = Unit
    }
}

/** Only types and allowlisted media categories: never log Throwable messages or stack traces. */
private fun Throwable.previewFailureSummary(): String {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val chain = mutableListOf<String>()
    var current: Throwable? = this
    while (current != null && chain.size < 8 && seen.add(current)) {
        val error = current
        val category = when (error) {
            is CancellationException -> "CANCELLED"
            is java.net.SocketTimeoutException -> "TIMEOUT"
            is java.net.UnknownHostException -> "DNS"
            is javax.net.ssl.SSLException -> "TLS"
            is java.net.ConnectException -> "CONNECT"
            is java.io.IOException -> "IO"
            is IllegalArgumentException -> "ARGUMENT"
            else -> "OTHER"
        }
        val media = if (error is com.sesameware.domain.model.response.CCTVMediaFailure) {
            val safeStage = when (error.stage) {
                "parameters", "allocation", "JSON", "session URL", "transport", "body", "image", "image body" -> error.stage
                else -> "OTHER"
            }
            ":mediaCategory=$safeStage:permanent=${error.permanent}:http=${error.status}"
        } else ""
        chain += "${error.javaClass.simpleName}:$category$media"
        current = error.cause
    }
    return "causeChain=${chain.joinToString("->")}${if (current != null) "->TRUNCATED" else ""}"
}
