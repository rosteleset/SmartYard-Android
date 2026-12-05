package com.sesameware.smartyard_oem.ui.common.player

import android.os.Parcelable
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.signature.ObjectKey
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.model.response.CCTVData
import kotlinx.coroutines.*
import kotlinx.parcelize.Parcelize
import java.nio.ByteBuffer
import java.security.MessageDigest
import timber.log.Timber

/** Logical identity, never a one-use session URL. toString is safe for Glide diagnostics. */
@Parcelize
class CCTVPreview(val camera: CCTVData, val timestampMs: Long? = null, val timeZone: String = "UTC") : Parcelable {
    val cacheKey: String get() = MessageDigest.getInstance("SHA-256").digest(
        "${camera.serverType}|${camera.id}|${camera.url.trim()}|${camera.token.trim()}|${camera.previewCacheTimestamp}|$timestampMs|$timeZone".toByteArray()
    ).joinToString("") { "%02x".format(it) }
    override fun equals(other: Any?) = other is CCTVPreview && cacheKey == other.cacheKey
    override fun hashCode() = cacheKey.hashCode()
    override fun toString() = "CCTVPreview($cacheKey)"
}

/** Resolution and byte download form one cancellable fetch; Glide caches by logical identity. */
class CCTVPreviewModelLoader(private val interactor: CCTVInteractor) : ModelLoader<CCTVPreview, ByteBuffer> {
    override fun handles(model: CCTVPreview) = true
    override fun buildLoadData(model: CCTVPreview, width: Int, height: Int, options: com.bumptech.glide.load.Options) =
        ModelLoader.LoadData(ObjectKey(model.cacheKey), object : DataFetcher<ByteBuffer> {
            private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            @Volatile private var stream: ByteBuffer? = null
            override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in ByteBuffer>) {
                scope.launch {
                    try {
                        Timber.tag("CCTVPreview").d("FETCH start camera=%s server=%s key=%s size=%sx%s", model.camera.id, model.camera.serverType, model.cacheKey.take(12), width, height)
                        val bytes = interactor.loadPreview(model.camera, model.timestampMs, model.timeZone)
                        val kind = when {
                            bytes.size >= 8 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp" -> "MP4"
                            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() -> "JPEG"
                            bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "PNG"
                            bytes.firstOrNull() == '<'.code.toByte() -> "XML/HTML"
                            bytes.firstOrNull() == '{'.code.toByte() -> "JSON"
                            else -> "UNKNOWN"
                        }
                        Timber.tag("CCTVPreview").d("FETCH received camera=%s bytes=%s kind=%s", model.camera.id, bytes.size, kind)
                        ensureActive()
                        val input = ByteBuffer.wrap(bytes)
                        stream = input
                        ensureActive()
                        callback.onDataReady(input)
                    } catch (e: CancellationException) {
                        Timber.tag("CCTVPreview").d("FETCH cancelled camera=%s", model.camera.id)
                        throw e
                    } catch (e: Exception) {
                        Timber.tag("CCTVPreview").w("FETCH failed camera=%s error=%s cause=%s", model.camera.id, e.javaClass.simpleName, e.cause?.javaClass?.simpleName)
                        if (isActive) callback.onLoadFailed(java.io.IOException("Camera preview unavailable"))
                    }
                }
            }
            override fun cleanup() { scope.cancel(); stream = null }
            override fun cancel() {
                Timber.tag("CCTVPreview").d("FETCH cancel requested camera=%s", model.camera.id)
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
