package com.sesameware.data

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import androidx.room.Room
import com.chuckerteam.chucker.api.ChuckerInterceptor
import com.google.gson.Gson
import com.sesameware.data.interceptors.CommonInterceptor
import com.sesameware.data.interceptors.SessionInterceptor
import com.sesameware.data.local.db.ItemsDatabase
import com.sesameware.data.network.AndroidNetworkMonitor
import com.sesameware.data.prefs.PreferenceStorage
import com.sesameware.data.prefs.SharedPreferenceStorage
import com.sesameware.data.remote.TeledomApi
import com.sesameware.data.repository.AddressRepositoryImpl
import com.sesameware.data.repository.AuthRepositoryImpl
import com.sesameware.data.repository.CCTVRepositoryImpl
import com.sesameware.data.repository.DatabaseRepositoryImpl
import com.sesameware.data.repository.ExtRepositoryImpl
import com.sesameware.data.repository.FRSRepositoryImpl
import com.sesameware.data.repository.GeoRepositoryImpl
import com.sesameware.data.repository.InboxRepositoryImpl
import com.sesameware.data.repository.IssueRepositoryImpl
import com.sesameware.data.repository.LPRSRepositoryImpl
import com.sesameware.data.repository.NotificationChannelManagerImpl
import com.sesameware.data.repository.OfflineCacheSession
import com.sesameware.data.repository.PayRepositroyImpl
import com.sesameware.data.repository.PlayerLogRepositoryImpl
import com.sesameware.data.repository.SipRepositoryImpl
import com.sesameware.data.repository.SoundSettingsRepositoryImpl
import com.sesameware.data.repository.WebRtcStreamingRepositoryImpl
import com.sesameware.domain.interfaces.AddressRepository
import com.sesameware.domain.interfaces.AuthRepository
import com.sesameware.domain.interfaces.CCTVRepository
import com.sesameware.domain.interfaces.DatabaseRepository
import com.sesameware.domain.interfaces.ExtRepository
import com.sesameware.domain.interfaces.FRSRepository
import com.sesameware.domain.interfaces.GeoRepository
import com.sesameware.domain.interfaces.InboxRepository
import com.sesameware.domain.interfaces.IssueRepository
import com.sesameware.domain.interfaces.LPRSRepository
import com.sesameware.domain.interfaces.NetworkMonitor
import com.sesameware.domain.interfaces.NotificationChannelManager
import com.sesameware.domain.interfaces.PayRepository
import com.sesameware.domain.interfaces.PlayerLogRepository
import com.sesameware.domain.interfaces.SipRepository
import com.sesameware.domain.interfaces.SoundSettingsRepository
import com.sesameware.domain.interfaces.WebRtcStreamingRepository
import com.sesameware.domain.model.response.ProviderConfig
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.java.KoinJavaComponent.get
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.Logging
import org.webrtc.PeerConnectionFactory
import org.webrtc.VideoDecoderFactory
import org.webrtc.VideoEncoderFactory
import org.webrtc.audio.AudioDeviceModule
import org.webrtc.audio.JavaAudioDeviceModule
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import timber.log.Timber
import java.util.concurrent.TimeUnit

object DataModule {
    // Temporary startup diagnostics. Set false to restore normal DEBUG negotiation/logging.
    // Both are additionally gated by BuildConfig.DEBUG; release behavior is unchanged.
    const val DEBUG_WEBRTC_H265_ONLY = false
    const val DEBUG_WEBRTC_DECODER_NATIVE_LOGGING = true

    // Case-insensitive subsystem allowlist, including filename/class spelling variants.
    // Native tags vary between builds and individual logging sites may be compiled out.
    private val webRtcDecoderLogTags = setOf(
        "androidvideodecoder", "hardwarevideodecoderfactory", "mediacodecvideodecoder",
        "defaultvideodecoderfactory", "softwarevideodecoderfactory", "videodecoderfactory",
        "internaldecoderfactory", "builtinvideodecoderfactory",
        "videostreamdecoder", "videoreceivestream", "videoreceivestream2",
        "rtpvideostreamreceiver", "rtpvideostreamreceiver2", "videortpdepacketizer",
        "videortpdepacketizerh265", "h265bitstreamparser", "h265spsparser", "h265ppsparser",
        "h265vpsparser", "h265common", "videodecodersoftwarefallbackwrapper",
        "packetbuffer", "h26xpacketbuffer", "h265packetbuffer", "h265vpsspsppstracker",
        "rtpframeobject", "framebuffer", "framebuffer2", "framebuffer3", "framebufferproxy",
        "framebuffercontroller", "frameassembly", "framereferencefinder", "rtpframereferencefinder",
        "rtpframeidonlyreffinder", "rtpseqnumonlyreffinder", "rtph265reffinder",
        "decodedframecallback", "genericdecoder", "videodecoder", "videoreceiver", "videocoding"
    )
    private val nativeLogLock = Any()
    private var nativeLogWindowMs = 0L
    private var nativeLogCount = 0
    private var nativeLogSuppressed = 0L
    private val nativeLogTagCounts = mutableMapOf<String, Int>()
    private val nativeTagCharacters = Regex("[^a-z0-9]")
    // Drop the entire message rather than risk forwarding a multiline SDP/credential/endpoint.
    private val sensitiveNativeMessage = Regex(
        "(?i)(?:https?://|wss?://|stuns?:|turns?:|ice[-_ ]?(?:ufrag|pwd)|password|credential|" +
                "authorization|bearer|token|fingerprint|candidate:|(?:^|[\\r\\n])[amcvos]=|" +
                "\\b(?:[0-9]{1,3}\\.){3}[0-9]{1,3}\\b|(?:[a-f0-9]{0,4}:){2,}[a-f0-9:.]*)"
    )

    private fun logWebRtcReceiveMessage(message: String, severity: Logging.Severity, tag: String) {
        val subsystem = tag.substringAfterLast('/').substringAfterLast('\\')
            .lowercase(java.util.Locale.ROOT).removeSuffix(".cc").removeSuffix(".cpp")
            .replace(nativeTagCharacters, "")
        if (subsystem !in webRtcDecoderLogTags) return
        // No dynamic map keys from messages; memory use is bounded by the subsystem allowlist.
        val suppressed = synchronized(nativeLogLock) {
            val now = SystemClock.elapsedRealtime()
            if (now - nativeLogWindowMs >= 1_000L) {
                nativeLogWindowMs = now
                nativeLogCount = 0
                nativeLogTagCounts.clear()
            }
            val important = severity == Logging.Severity.LS_WARNING || severity == Logging.Severity.LS_ERROR
            val bucket = "$subsystem/$important"
            val tagCount = nativeLogTagCounts[bucket] ?: 0
            // Reserve capacity for warnings/errors even when verbose packet logs are busy.
            if (nativeLogCount >= (if (important) 40 else 30) || tagCount >= 6) {
                nativeLogSuppressed++
                return
            }
            nativeLogCount++
            nativeLogTagCounts[bucket] = tagCount + 1
            nativeLogSuppressed.also { nativeLogSuppressed = 0 }
        }
        val safeMessage = if (sensitiveNativeMessage.containsMatchIn(message)) {
            "<message omitted: sensitive/endpoint/SDP pattern>"
        } else message.take(600).replace('\r', ' ').replace('\n', ' ')
        val text = "[$severity][$subsystem] suppressedSinceLast=$suppressed $safeMessage"
        when (severity) {
            Logging.Severity.LS_ERROR -> Timber.tag("WRTC-NATIVE").e(text)
            Logging.Severity.LS_WARNING -> Timber.tag("WRTC-NATIVE").w(text)
            else -> Timber.tag("WRTC-NATIVE").d(text)
        }
    }

    var BASE_URL = BuildConfig.PROVIDER_URL
    var providerConfig: ProviderConfig
        set(value) {
            val prefs: PreferenceStorage = get(PreferenceStorage::class.java)
            prefs.providerConfig = value
        }
        get() {
            val prefs: PreferenceStorage = get(PreferenceStorage::class.java)
            return prefs.providerConfig ?: ProviderConfig()
        }
    var providerName = BuildConfig.PROVIDER_NAME
    var defaultPhonePattern = BuildConfig.DEFAULT_PHONE_PATTERN
    var phonePattern: String = defaultPhonePattern
    var defaultLicensePlatePattern = BuildConfig.DEFAULT_LICENSE_PLATE_PATTERN
    var licensePlatePattern: String = defaultLicensePlatePattern
    var xDmApiRefresh = false
    val serverTz: String
        get() = providerConfig.timeZone.orEmpty().ifEmpty { BuildConfig.SERVER_TZ }
//    val mapBoxToken = BuildConfig.MAP_BOX_TOKEN

    fun create() = module {
        single { createHttpClient(get(), get()) }

        single(named("clean")) { createCleanHttpClient(get()) }

        single { createApi(get(), get()) }

        single { createMoshi() }

        single {
            Room.databaseBuilder(get(), ItemsDatabase::class.java, ItemsDatabase.DATABASE_NAME)
                .addMigrations(ItemsDatabase.MIGRATION_4_5)
                .fallbackToDestructiveMigration(false)
                .build()
        }

        single { createChuckerInterceptor(get()) }

        single { PlayerLogRepositoryImpl() as PlayerLogRepository }

        single { get<ItemsDatabase>().itemDao() }

        single { get<ItemsDatabase>().offlineAddressDao() }

        factory { DatabaseRepositoryImpl(get()) as DatabaseRepository }

        factory { AuthRepositoryImpl(get(), get()) as AuthRepository }

        single { OfflineCacheSession() }

        factory { AddressRepositoryImpl(get(), get(), get(), get(), get()) as AddressRepository }

        factory { GeoRepositoryImpl(get(), get()) as GeoRepository }

        factory { IssueRepositoryImpl(get(), get()) as IssueRepository }

        factory { InboxRepositoryImpl(get(), get()) as InboxRepository }

        factory { CCTVRepositoryImpl(get(), get()) as CCTVRepository }

        factory { PayRepositroyImpl(get(), get()) as PayRepository }

        factory { SipRepositoryImpl(get(), get()) as SipRepository }

        factory<SoundSettingsRepository> {
            SoundSettingsRepositoryImpl(get() )
        }

        factory { FRSRepositoryImpl(get(), get()) as FRSRepository }

        factory { LPRSRepositoryImpl(get(), get()) as LPRSRepository }

        factory { ExtRepositoryImpl(get(), get()) as ExtRepository }

        single<NotificationChannelManager> { NotificationChannelManagerImpl(androidContext(), get())}

        single {
            createStorage(androidContext(), get())
        } bind PreferenceStorage::class

        single<EglBase> { EglBase.create() }

        single<Gson> { Gson() }

        single<VideoDecoderFactory> {
            val eglBase: EglBase = get()
            UniversalVideoDecoderFactory(eglBase.eglBaseContext)
        }

        single<VideoEncoderFactory> {
            val eglBase: EglBase = get()
            DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
        }

        single<AudioDeviceModule> {
            val context = androidContext()
            JavaAudioDeviceModule.builder(context)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .createAudioDeviceModule()
        }

        single<PeerConnectionFactory> {
            val context = androidContext()
            Timber.tag("WRTC-CONFIG").i(
                "factoryInit debug=%s h265OnlyFlag=%s nativeLoggingFlag=%s nativeEffective=%s threshold=LS_VERBOSE allowlisted=true rateLimit=40/s,6/tag/priority/s (compiled-in logs only)",
                BuildConfig.DEBUG, DEBUG_WEBRTC_H265_ONLY, DEBUG_WEBRTC_DECODER_NATIVE_LOGGING,
                BuildConfig.DEBUG && DEBUG_WEBRTC_DECODER_NATIVE_LOGGING
            )

            val options = PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(true)
                .setFieldTrials("WebRTC-H264HighProfile/Enabled/")
                .apply {
                    if (BuildConfig.DEBUG && DEBUG_WEBRTC_DECODER_NATIVE_LOGGING) {
                        // Supported Java + native sink. Do not also enable unfiltered debug output.
                        setInjectableLogger(
                            { message, severity, tag -> logWebRtcReceiveMessage(message, severity, tag) },
                            Logging.Severity.LS_VERBOSE
                        )
                    }
                }
                .createInitializationOptions()
            PeerConnectionFactory.initialize(options)

            PeerConnectionFactory.builder()
                .setAudioDeviceModule(get<AudioDeviceModule>())
                .setVideoDecoderFactory(get<VideoDecoderFactory>())
                .setVideoEncoderFactory(get<VideoEncoderFactory>())
                .createPeerConnectionFactory()
        }

        single { WebRtcStreamingRepositoryImpl(get(), get(named("clean")), get()) as WebRtcStreamingRepository }

        single<NetworkMonitor> { AndroidNetworkMonitor(androidContext()) }
    }

    fun createChuckerInterceptor(applicationContext: Context): Interceptor =
        ChuckerInterceptor.Builder(applicationContext)
            .maxContentLength(250_000L)
            .alwaysReadResponseBody(true)
            .build()

    private fun createApi(client: OkHttpClient, moshi: Moshi): TeledomApi {
        return Retrofit.Builder()
            .baseUrl(BASE_URL.ifEmpty { "http://localhost" })
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(TeledomApi::class.java)
    }



    private fun createHttpClient(
        chuckerInterceptor: Interceptor,
        preferenceStorage: PreferenceStorage
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
        with(builder) {
            connectTimeout(30, TimeUnit.SECONDS)
            readTimeout(30, TimeUnit.SECONDS)
            writeTimeout(30, TimeUnit.SECONDS)
            addInterceptor(CommonInterceptor())
            addInterceptor(SessionInterceptor(preferenceStorage))
            if (BuildConfig.DEBUG) {
                addNetworkInterceptor(chuckerInterceptor)
            }
            addNetworkInterceptor(loggingInterceptor())
        }
        return builder.build()
    }

    private fun createCleanHttpClient(chuckerInterceptor: Interceptor): OkHttpClient {
        val builder = OkHttpClient.Builder()

        with (builder) {
            retryOnConnectionFailure(true)
            if (BuildConfig.DEBUG) {
                addNetworkInterceptor(chuckerInterceptor)
            }
            addNetworkInterceptor(loggingInterceptor())
        }
        return builder.build()
    }

    private fun loggingInterceptor(): Interceptor {
        val logger =
            HttpLoggingInterceptor.Logger { message ->
                Timber.tag("OkHttp").d(message)
                val crashlytics = Crashlytics.getInstance()
                crashlytics.log("OkHttp $message")
            }
        return HttpLoggingInterceptor(logger).apply {
            level = HttpLoggingInterceptor.Level.BODY
        }
    }

    private fun createMoshi(): Moshi {
        return Moshi.Builder()
            .add(KotlinJsonAdapterFactory())
            .build()
    }

    private fun createStorage(appContext: Context, gson: Gson): SharedPreferenceStorage =
        SharedPreferenceStorage(appContext, gson).also { preferences ->
            // Restore before any repository can read the offline cache owner, including
            // direct MainActivity cold launches. Keep the exact persisted URL: it is
            // part of the owner hash, and a selected provider must beat OEM defaults.
            preferences.providerBaseUrl?.takeIf { it.isNotBlank() }?.let {
                BASE_URL = it
            }
        }
}
