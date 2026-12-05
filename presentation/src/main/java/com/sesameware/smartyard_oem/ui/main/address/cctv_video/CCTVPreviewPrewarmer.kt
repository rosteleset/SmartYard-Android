package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.signature.ObjectKey
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVDataNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import timber.log.Timber
import java.util.concurrent.TimeUnit

/** Warms original image DATA, independent of the carousel's eventual target dimensions. */
internal class CCTVPreviewPrewarmer(
    context: Context,
    private val scope: CoroutineScope
) {
    private val applicationContext = context.applicationContext
    private val requests by lazy { Glide.with(applicationContext) }
    private data class Preview(val url: com.sesameware.smartyard_oem.ui.common.player.CCTVPreview, val signature: String)

    private val queue = Channel<Preview>(64)
    private val lock = Any()
    private val pending = mutableSetOf<Preview>()
    // Keep deduplication memory bounded; evicted entries still benefit from Glide's disk cache.
    private val completed = object : LinkedHashMap<Preview, Unit>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Preview, Unit>?): Boolean =
            size > 1024
    }

    init {
        repeat(3) {
            scope.launch(Dispatchers.IO) {
                for (preview in queue) {
                    var succeeded = false
                    Timber.tag("CCTVPreview").d("WARM start camera=%s key=%s", preview.url.camera.id, preview.signature.take(12))
                    try {
                        val target = requests.asBitmap()
                            .load(preview.url)
                            .signature(ObjectKey(preview.signature))
                            .diskCacheStrategy(DiskCacheStrategy.DATA)
                            .skipMemoryCache(true)
                            .priority(Priority.LOW)
                            .submit(480, 270)
                        try {
                            runInterruptible { target.get(30, TimeUnit.SECONDS) }
                            succeeded = true
                            Timber.tag("CCTVPreview").d("WARM ready camera=%s", preview.url.camera.id)
                        } finally {
                            requests.clear(target)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val glide = e.cause as? com.bumptech.glide.load.engine.GlideException
                        Timber.tag("CCTVPreview").w("WARM failed camera=%s error=%s roots=%s", preview.url.camera.id, e.javaClass.simpleName,
                            glide?.rootCauses?.joinToString { "${it.javaClass.simpleName}@${it.stackTrace.firstOrNull()}" })
                    } finally {
                        synchronized(lock) {
                            pending.remove(preview)
                            if (succeeded) completed[preview] = Unit
                        }
                    }
                }
            }
        }
    }

    fun prewarm(cameras: List<CCTVData>) {
        Timber.tag("CCTVPreview").d("WARM list count=%s", cameras.size)
        scope.launch(Dispatchers.Default) { cameras.forEach { enqueue(it) } }
    }

    fun prewarm(root: CCTVDataNode) {
        scope.launch(Dispatchers.Default) {
            suspend fun visit(node: CCTVDataNode) {
                node.cameras?.forEach { enqueue(it) }
                node.childGroups?.forEach { visit(it) }
            }
            visit(root)
        }
    }

    private suspend fun enqueue(camera: CCTVData) {
        try {
            val model = com.sesameware.smartyard_oem.ui.common.player.CCTVPreview(camera)
            val preview = Preview(model, model.cacheKey)
            synchronized(lock) {
                if (completed[preview] != null) return
                if (!pending.add(preview)) return
            }
            try {
                // Backpressure suspends only this background producer, never navigation.
                queue.send(preview)
            } catch (e: Exception) {
                synchronized(lock) { pending.remove(preview) }
                throw e
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // URL/signature failures must not prevent other cameras from being queued.
            Timber.d("CCTV preview could not be queued")
        }
    }
}
