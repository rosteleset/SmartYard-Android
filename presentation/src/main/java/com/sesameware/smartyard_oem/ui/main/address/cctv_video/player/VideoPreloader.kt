package com.sesameware.smartyard_oem.ui.main.address.cctv_video.player
import android.content.Context
import androidx.core.net.toUri
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.source.hls.offline.HlsDownloader
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.cache.CacheWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import timber.log.Timber
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap

class VideoPreloader(context: Context) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val activePreloads = ConcurrentHashMap<String, Job>()
    private val cacheDataSourceFactory = VideoCacheManager.getCacheDataSourceFactory(context)

    fun preloadMp4(url: String, preloadSizeInBytes: Long = 1024 * 1024) {
        if (activePreloads.containsKey(url)) return

        val job = scope.launch {
            try {
                runInterruptible {
                    val uri = url.toUri()
                    val dataSpec = DataSpec.Builder()
                        .setUri(uri)
                        .setLength(preloadSizeInBytes)
                        .build()

                    val cacheDataSource = cacheDataSourceFactory.createDataSource()
                    val cacheWriter = CacheWriter(cacheDataSource, dataSpec, null, null)

                    cacheWriter.cache()
                }
            } catch (e: Exception) {
                handleCancellationException(e)
            } finally {
                activePreloads.remove(url)
            }
        }
        activePreloads[url] = job
    }

    fun preloadHls(url: String, maxBytes: Long = 1024 * 1024) {
        if (activePreloads.containsKey(url)) return

        val job = scope.launch {
            try {
                runInterruptible {
                    val mediaItem = MediaItem.fromUri(url)
                    val downloader = HlsDownloader(mediaItem, cacheDataSourceFactory)

                    downloader.download { _, bytesDownloaded, _ ->
                        if (bytesDownloaded >= maxBytes) {
                            downloader.cancel()
                        }
                    }
                }
            } catch (e: Exception) {
                handleCancellationException(e)
            } finally {
                activePreloads.remove(url)
            }
        }
        activePreloads[url] = job
    }

    fun cancelPreload(url: String) {
        activePreloads[url]?.let { job ->
            job.cancel()
            activePreloads.remove(url)
        }
    }

    fun cancelAll() {
        activePreloads.values.forEach { it.cancel() }
        activePreloads.clear()
    }

    private fun handleCancellationException(e: Exception) {
        when (e) {
            is CancellationException,
            is InterruptedException,
            is InterruptedIOException -> {}
            is IOException -> {
                Timber.e(e)
            }
            else -> {
                Timber.e(e)
            }
        }
    }
}