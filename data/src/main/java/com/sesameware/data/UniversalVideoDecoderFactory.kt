package com.sesameware.data

import android.media.MediaCodecList
import android.media.MediaCodecInfo.CodecProfileLevel as Avc
import android.media.MediaFormat
import android.os.Build
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.HardwareVideoDecoderFactory
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoDecoder
import org.webrtc.VideoDecoderFactory
import timber.log.Timber
import java.util.Locale

/**
 * Preserves DefaultVideoDecoderFactory's codecs/fallbacks and appends hardware-only AVC variants.
 * Ordinary Baseline also accepts hardware reporting only Constrained Baseline (camera workaround).
 * Reported profile/level support is not a guarantee that a particular stream will decode.
 */
class UniversalVideoDecoderFactory(
    private val eglContext: EglBase.Context?,
) : VideoDecoderFactory {

    private val delegate = DefaultVideoDecoderFactory(eglContext)

    private data class Route(val codec: VideoCodecInfo, val factory: VideoDecoderFactory)
    private data class H264Format(val profile: String, val level: Int, val packetization: String)

    private val routes: List<Route> by lazy {
        val result = baseCodecs.mapTo(mutableListOf()) { Route(it, delegate) }
        for (route in hardwareRoutes) {
            // Factories belong to this instance; the process cache never retains an EGL context.
            val factory = HardwareVideoDecoderFactory(eglContext) { info ->
                info.name in route.decoderNames
            }
            result.add(Route(route.codec, factory))
        }
        result.distinctBy { it.codec.name.uppercase(Locale.ROOT) to it.codec.params }
    }

    private data class HardwareRoute(val codec: VideoCodecInfo, val decoderNames: Set<String>)
    private data class ProfileLevel(val profile: Int, val level: Int)

    private companion object {
        const val TAG = "UniversalVideoDecoder"
        val H264_LEVELS = listOf(
            10, 11, 12, 13, 20, 21, 22, 30, 31, 32, 40, 41, 42, 50, 51, 52
        )

        // Capability discovery is EGL-independent. Default lazy synchronization also prevents
        // concurrent PeerConnections from repeating the process-wide scan.
        val baseCodecs: List<VideoCodecInfo> by lazy {
            try {
                DefaultVideoDecoderFactory(null).supportedCodecs.toList()
            } catch (error: RuntimeException) {
                Timber.tag(TAG).w(error, "Unable to query default decoder capabilities")
                emptyList()
            }
        }

        val hardwareRoutes: List<HardwareRoute> by lazy {
            discoverHardwareRoutes()
        }

        private fun discoverHardwareRoutes(): List<HardwareRoute> {
            val decoders = discoverH264Decoders()
            val result = mutableListOf<HardwareRoute>()
            // Highest first: native WebRTC deduplicates H264 by semantic profile and
            // packetization-mode, not by level. Only retain the highest verified HW route.
            // Its native SDP parser accepts levels only up to 5.2. Android may report
            // Level 6+, but advertising it makes even same-profile matching fail.
            val levels = listOf(
                "34" to Avc.AVCLevel52,
                "33" to Avc.AVCLevel51,
                "32" to Avc.AVCLevel5,
                "2a" to Avc.AVCLevel42,
                "29" to Avc.AVCLevel41,
                "28" to Avc.AVCLevel4,
                "20" to Avc.AVCLevel32,
                "1f" to Avc.AVCLevel31
            )
            val profiles = listOf(
                "4d00" to Avc.AVCProfileMain,
                "6400" to Avc.AVCProfileHigh,
                "640c" to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    Avc.AVCProfileConstrainedHigh
                } else {
                    Avc.AVCProfileHigh
                },
                "4200" to Avc.AVCProfileBaseline,
                "42e0" to Avc.AVCProfileBaseline
            )
            for ((prefix, profile) in profiles) {
                for ((suffix, level) in levels) {
                    val names = decoders.filterValues { supportsH264(it, profile, level) }.keys
                    if (names.isEmpty()) continue
                    val codec = VideoCodecInfo(
                        "H264",
                        mapOf(
                            "level-asymmetry-allowed" to "1",
                            "packetization-mode" to "1",
                            "profile-level-id" to (prefix + suffix)
                        ),
                        emptyList()
                    )
                    result.add(HardwareRoute(codec, names.toSet()))
                    break
                }
            }
            return result
        }

        private fun discoverH264Decoders(): Map<String, List<ProfileLevel>> {
            val infos = try {
                // Match the ALL_CODECS list used by this WebRTC SDK.
                MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            } catch (error: RuntimeException) {
                Timber.tag(TAG).w(error, "Unable to enumerate H264 decoders")
                return emptyMap()
            }
            val result = mutableMapOf<String, List<ProfileLevel>>()
            for (info in infos) {
                try {
                    if (info.isEncoder) continue
                    val type = info.supportedTypes.firstOrNull {
                        it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true)
                    } ?: continue
                    val levels = info.getCapabilitiesForType(type).profileLevels.map {
                        ProfileLevel(it.profile, it.level)
                    }
                    if (levels.isEmpty()) continue
                    // Probe once per AVC decoder, not once per profile/level. Let WebRTC
                    // enforce its own hardware and color-format rules (including pre-29).
                    val probe = HardwareVideoDecoderFactory(null) { it.name == info.name }
                    if (probe.supportedCodecs.any { it.name.equals("H264", true) }) {
                        result[info.name] = levels
                    }
                } catch (error: RuntimeException) {
                    Timber.tag(TAG).w(error, "Unable to query H264 decoder")
                }
            }
            return result
        }

        private fun supportsH264(levels: List<ProfileLevel>, profile: Int, level: Int): Boolean =
            levels.any {
                val baseline = profile == Avc.AVCProfileBaseline &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 &&
                    it.profile == Avc.AVCProfileConstrainedBaseline
                // Android AVC level constants are ordered bit flags from Level 3.1 up;
                // all our requested levels are >= 3.1, so Level 1b cannot affect this test.
                // Ordinary High also covers its Constrained High subset, not vice versa.
                val constrainedHigh = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 &&
                    profile == Avc.AVCProfileConstrainedHigh && it.profile == Avc.AVCProfileHigh
                (it.profile == profile || baseline || constrainedHigh) && it.level >= level
            }
    }

    private val advertisedCodecs: List<VideoCodecInfo> by lazy {
        val result = mutableListOf<VideoCodecInfo>()
        for (route in routes) {
            val codec = route.codec
            val format = if (codec.name.equals("H264", true)) parseH264(codec.params) else null
            val index = if (format == null) -1 else result.indexOfFirst {
                val existing = if (it.name.equals("H264", true)) parseH264(it.params) else null
                existing != null && existing.profile == format.profile &&
                    existing.packetization == format.packetization
            }
            if (index < 0) {
                result.add(codec)
            } else {
                val existing = parseH264(result[index].params)
                if (format != null && existing != null && format.level > existing.level) {
                    // Replace in place to preserve the SDK's codec preference order.
                    result[index] = codec
                }
            }
        }
        Timber.tag(TAG).d(
            "Advertised H264 capabilities: %s",
            result.filter { it.name.equals("H264", ignoreCase = true) }.joinToString { codec ->
                "${codec.params["profile-level-id"] ?: "42e01f"}" +
                    "/pm=${codec.params["packetization-mode"] ?: "0"}"
            }
        )
        result
    }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = advertisedCodecs.toTypedArray()

    override fun createDecoder(codecInfo: VideoCodecInfo?): VideoDecoder? {
        if (codecInfo == null) return null
        val name = if (codecInfo.name.equals("HEVC", true)) "H265" else codecInfo.name
        val route = if (name.equals("H264", true)) {
            val requested = parseH264(codecInfo.params) ?: return null
            routes.firstOrNull {
                if (!it.codec.name.equals("H264", true)) {
                    false
                } else {
                    val advertised = parseH264(it.codec.params)
                    advertised != null && requested.profile == advertised.profile &&
                        requested.packetization == advertised.packetization &&
                        requested.level <= advertised.level
                }
            }
        } else {
            // In particular, HEVC answers may carry fmtp absent from the advertised entry.
            routes.firstOrNull { it.codec.name.equals(name, true) }
        } ?: return null

        // Retain the requested fmtp (including negotiated levels and HEVC parameters),
        // only canonicalizing the name for WebRTC's case-sensitive enum lookup.
        val requested = if (codecInfo.name == route.codec.name) codecInfo else VideoCodecInfo(
            route.codec.name, codecInfo.params, codecInfo.scalabilityModes
        )
        return route.factory.createDecoder(requested)
    }

    // H264Utils is package-private in this SDK. These are WebRTC's semantic profile
    // masks, not literal prefix comparisons (e.g. 4d80 and 42e0 can both mean CB).
    private fun parseH264(params: Map<String, String>): H264Format? {
        val id = params["profile-level-id"] ?: "42e01f"
        if (id.length != 6 || id.any { it.digitToIntOrNull(16) == null }) return null
        val value = id.toIntOrNull(16) ?: return null
        val profileIdc = value ushr 16
        val constraints = (value ushr 8) and 0xff
        val levelIdc = value and 0xff
        val profile = when (profileIdc) {
            0x42 if (constraints and 0x4f) == 0x40 -> "CB"
            0x4d if (constraints and 0x8f) == 0x80 -> "CB"
            0x58 if (constraints and 0xcf) == 0xc0 -> "CB"
            0x42 if (constraints and 0x4f) == 0 -> "B"
            0x58 if (constraints and 0xcf) == 0x80 -> "B"
            0x4d if (constraints and 0xaf) == 0 -> "M"
            0x64 if constraints == 0 -> "H"
            0x64 if constraints == 0x0c -> "CH"
            0xf4 if constraints == 0 -> "P444"
            else -> return null
        }
        val level = if (levelIdc == 11 && (constraints and 0x10) != 0) {
            if (profile !in listOf("CB", "B", "M")) return null
            1 // Level 1b lies strictly between Level 1 and Level 1.1.
        } else {
            val index = H264_LEVELS.indexOf(levelIdc)
            if (index < 0) return null
            index * 2
        }
        val packetization = params["packetization-mode"] ?: "0"
        if (packetization != "0" && packetization != "1") return null
        return H264Format(profile, level, packetization)
    }

}
