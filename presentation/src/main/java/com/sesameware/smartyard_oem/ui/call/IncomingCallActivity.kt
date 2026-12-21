package com.sesameware.smartyard_oem.ui.call

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.app.ActivityCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.sesameware.domain.model.PushCallData
import com.sesameware.domain.utils.doDelayed
import com.sesameware.domain.utils.listenerGeneric
import com.sesameware.smartyard_oem.CCallState
import com.sesameware.smartyard_oem.CRegistrationState
import com.sesameware.smartyard_oem.CallStateSimple
import com.sesameware.smartyard_oem.CommonActivity
import com.sesameware.smartyard_oem.EventObserver
import com.sesameware.smartyard_oem.LinphoneProvider
import com.sesameware.smartyard_oem.LinphoneService
import com.sesameware.smartyard_oem.MessagingService.Companion.CALL_STUN
import com.sesameware.smartyard_oem.MessagingService.Companion.CALL_STUN_TRANSPORT
import com.sesameware.smartyard_oem.MessagingService.Companion.CALL_TURN_PASSWORD
import com.sesameware.smartyard_oem.MessagingService.Companion.CALL_TURN_USERNAME
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.ActivityIncomingCallBinding
import com.sesameware.smartyard_oem.show
import com.sesameware.smartyard_oem.ui.setContentEnabled
import com.sesameware.smartyard_oem.ui.showStandardAlert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.java.KoinJavaComponent.injectOrNull
import org.linphone.core.Call
import org.linphone.core.RegistrationState
import org.webrtc.DataChannel
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RendererCommon.RendererEvents
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import timber.log.Timber
import java.util.concurrent.TimeUnit
import kotlin.math.min

class IncomingCallActivity : CommonActivity(), KoinComponent, SensorEventListener {
    private lateinit var binding: ActivityIncomingCallBinding
    private val delegate: IncomingCallDelegate?
        by injectOrNull(IncomingCallDelegate::class.java)

    // WebRTC staff
    private val rootEglBase: EglBase by inject()
    private var webRtcFirstFrameRendered = false
    private var isWebRTCStopped = true
    private var peerConnection: PeerConnection? = null
    private var frameBitmap: Bitmap? = null
    private var isFrameCaptured = false

    private var isConnectedUiState: Boolean? = null
    private var lastPeepholeState: Boolean? = null

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    // Listener to maintain the first frame from WebRTC
    private val webRTCListener = object : EglRenderer.FrameListener {
        override fun onFrame(bitmap: Bitmap?) {
            if (isFrameCaptured) return

            isFrameCaptured = true

            val copy = bitmap?.copy(Bitmap.Config.ARGB_8888, false)

            Handler(Looper.getMainLooper()).post {
                if (isFinishing || isDestroyed) {
                    copy?.recycle()
                    return@post
                }
                val oldBitmap = frameBitmap
                frameBitmap = copy
                oldBitmap?.let { if (!it.isRecycled) it.recycle() }

                binding.mWebRTCView.removeFrameListener(this)
            }
        }
    }

    private val peerConnectionFactory: PeerConnectionFactory by inject()

    private fun buildPeerConnection(observer: PeerConnection.Observer): PeerConnection? {
        val iceServers = mutableListOf<PeerConnection.IceServer>()
        val stun = if (::mPushCallData.isInitialized) mPushCallData.stun else null
        if (!stun.isNullOrBlank()) {
            runCatching {
                val stunUri = if (stun.startsWith("stun:", ignoreCase = true) || stun.startsWith("turn:", ignoreCase = true)) {
                    stun
                } else {
                    "stun:$stun"
                }
                iceServers.add(PeerConnection.IceServer.builder(stunUri).createIceServer())
            }.onFailure { e ->
                Timber.e(e, "debug_webrtc invalid ice server uri: $stun")
            }
        }
        return runCatching {
            peerConnectionFactory.createPeerConnection(iceServers, observer)
        }.getOrNull()
    }

    fun addIceCandidate(iceCandidate: IceCandidate?) {
        peerConnection?.addIceCandidate(iceCandidate)
    }

    private fun createConnection() {
        peerConnection = buildPeerConnection(object : PeerConnection.Observer {
            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {
                Timber.d("debug_webrtc onSignalingChange")
            }

            override fun onIceConnectionChange(p0: PeerConnection.IceConnectionState?) {
                Timber.d("debug_webrtc onConnectionChange: $p0")
            }

            override fun onIceConnectionReceivingChange(p0: Boolean) {
                Timber.d("debug_webrtc onIceConnectionReceivingChange: $p0")
            }

            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {
                Timber.d("debug_webrtc onIceGatheringChange: $p0")
            }

            override fun onIceCandidate(p0: IceCandidate?) {
                Timber.d("debug_webrtc onIceCandidate: $p0")
                addIceCandidate(p0)
            }

            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {
                Timber.d("debug_webrtc onIceCandidatesRemoved: ${p0.contentToString()}")
            }

            override fun onAddStream(p0: MediaStream?) {
                Timber.d("debug_webrtc onAddStream: $p0")
                runCatching { p0?.videoTracks?.firstOrNull()?.addSink(binding.mWebRTCView) }
            }

            override fun onRemoveStream(p0: MediaStream?) {
                Timber.d("debug_webrtc onRemoveStream: $p0")
                runCatching { p0?.videoTracks?.firstOrNull()?.removeSink(binding.mWebRTCView) }
            }

            override fun onDataChannel(p0: DataChannel?) {
                Timber.d("debug_webrtc onDataChannel: $p0")
            }

            override fun onRenegotiationNeeded() {
                Timber.d("debug_webrtc onRenegotiationNeeded")
            }

            override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {
                Timber.d("debug_webrtc onAddTrack: $p0 \n ${p1.contentToString()}")
            }
        })
        if (peerConnection == null) {
            Timber.e("debug_webrtc peerConnection is null")
            return
        }
        peerConnection?.createConnection()
    }

    private fun PeerConnection.createConnection() {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }

        createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                Timber.d("debug_webrtc    onCreateSuccess    ${desc?.description}")

                setLocalDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        val videoUrl = if (::mPushCallData.isInitialized) mPushCallData.webRtcVideoUrl else ""
                        if (videoUrl.isBlank() ||
                            (!videoUrl.startsWith("http://", ignoreCase = true) &&
                             !videoUrl.startsWith("https://", ignoreCase = true))
                        ) {
                            Timber.e("debug_webrtc invalid videoUrl: $videoUrl")
                            return
                        }

                        val localSdp = desc?.description ?: ""
                        val body = RequestBody.create("application/sdp".toMediaTypeOrNull(), localSdp)
                        Timber.d("debug_webrtc    server URL $videoUrl")

                        lifecycleScope.launch(Dispatchers.IO) {
                            try {
                                val request = Request.Builder()
                                    .url(videoUrl)
                                    .post(body)
                                    .build()

                                httpClient.newCall(request).execute().use { response ->
                                    Timber.d("debug_webrtc    response code ${response.code}")
                                    if (response.isSuccessful) {
                                        val remoteSdp = response.body?.string()
                                        if (!remoteSdp.isNullOrEmpty()) {
                                            if (isWebRTCStopped || isFinishing || isDestroyed || peerConnection == null) {
                                                Timber.d("debug_webrtc WebRTC stopped or activity destroyed before setting remote description")
                                                return@use
                                            }
                                            val sdpAnswer = SessionDescription(SessionDescription.Type.ANSWER, remoteSdp)
                                            setRemoteDescription(object : SimpleSdpObserver() {
                                                override fun onSetSuccess() {
                                                    Timber.d("debug_webrtc onSetSuccessRemoteSession")
                                                }
                                            }, sdpAnswer)
                                        } else {
                                            Timber.e("debug_webrtc response body is null or empty")
                                        }
                                    } else {
                                        Timber.e("debug_webrtc WHEP response unsuccessful: ${response.code}")
                                    }
                                }
                            } catch (e: Exception) {
                                Timber.e(e, "debug_webrtc WHEP request failed")
                            }
                        }
                        Timber.d("debug_webrtc onSetSuccess")
                    }
                }, desc)
            }
        }, constraints)
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) {
            Timber.e("debug_webrtc onCreateFailure: $p0")
        }
        override fun onSetFailure(p0: String?) {
            Timber.e("debug_webrtc onSetFailure: $p0")
        }
    }

    private var mLinphone: LinphoneProvider? = null
    private var mTryingToOpenDoor: Boolean = false
    override val mViewModel by viewModel<IncomingCallActivityViewModel>()
    private lateinit var mPushCallData: PushCallData
    private val hasWebRTC: Boolean
        get() = ::mPushCallData.isInitialized &&
                mPushCallData.videoStream.isNotBlank() &&
                mPushCallData.videoStream != "null" &&
                (mPushCallData.videoStream.startsWith("http://", ignoreCase = true) ||
                 mPushCallData.videoStream.startsWith("https://", ignoreCase = true))
    private var hasSnapshot = true
    private var mSensorManager: SensorManager? = null
    private var mProximity: Sensor? = null
    private var useSpeaker = false

    private fun startWebRTC() {
        if (!isWebRTCStopped || !hasWebRTC) {
            return
        }

        runCatching {
            isFrameCaptured = false
            setupWebRtcView()
            binding.mWebRTCView.addFrameListener(webRTCListener, 1f)
            createConnection()
            isWebRTCStopped = false
        }.onFailure { e ->
            Timber.e(e, "debug_webrtc failed to start WebRTC")
            isWebRTCStopped = true
        }
    }

    private fun setupWebRtcView() {
        binding.mWebRTCView.run {
            setEnableHardwareScaler(true)
            init(rootEglBase.eglBaseContext, object : RendererEvents {
                override fun onFirstFrameRendered() {
                    Timber.d("debug_webrtc    onFirstFrameRendered")
                    webRtcFirstFrameRendered = true
                    lifecycleScope.launch(Dispatchers.Main) {
                        Timber.d("debug_webrtc    make mWebRTCView visible onFirstFrameRendered")
                        alpha = 1.0f
                        Timber.d("debug_webrtc    make mPeekImageView invisible onFirstFrameRendered")
                        binding.mPeekImageView.visibility = View.INVISIBLE
                    }
                }

                override fun onFrameResolutionChanged(videoWidth: Int, videoHeight: Int, rotation: Int) {
                    Timber.d("debug_webrtc    onFrameResolutionChanged")
                    val w = binding.mImageViewWrap.width
                    val h = binding.mImageViewWrap.height
                    if (w > 0 && h > 0 && videoWidth > 0 && videoHeight > 0) {
                        lifecycleScope.launch(Dispatchers.Main) {
                            val scale = min(h.toFloat() / videoHeight.toFloat(), w.toFloat() / videoWidth.toFloat())
                            layoutParams?.let { lp ->
                                lp.width = (scale * videoWidth).toInt()
                                lp.height = (scale * videoHeight).toInt()
                            }
                        }
                    }
                }
            })
            alpha = 0.0f
            visibility = View.VISIBLE
            bringToFront()
        }
        Timber.d("debug_webrtc    make mWebRTCView invisible on initWebRTC")
    }

    private fun stopWebRTC() {
        if (!isWebRTCStopped && hasWebRTC) {
            if (binding.mPeekImageView.isLaidOut && frameBitmap != null && !frameBitmap!!.isRecycled) {
                Timber.d("debug_webrtc    copy last frame")
                binding.mPeekImageView.setImageBitmap(frameBitmap)
            }
            Timber.d("debug_webrtc    make mWebRTCView invisible stopWebRtcConnection")
            binding.mWebRTCView.alpha = 0.0f
            binding.mWebRTCView.removeFrameListener(webRTCListener)
            runCatching { binding.mWebRTCView.release() }

            runCatching {
                peerConnection?.close()
                peerConnection?.dispose()
            }
            peerConnection = null

            isWebRTCStopped = true
            webRtcFirstFrameRendered = false
        }
    }

    private fun stopRinging() {
        CallRingingService.stop(this)
        cancelNotification()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
            stopRinging()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {

        enableEdgeToEdge(
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        super.onCreate(savedInstanceState)

        Timber.d("debug_dmm    onCreate")

        mSensorManager = this.getSystemService(SENSOR_SERVICE) as SensorManager
        mProximity = mSensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        setupUi()
        initClickListeners()
        setUiConnectionStatus(false)

        @Suppress("DEPRECATION") val fcmData = intent.extras?.get(PUSH_DATA) as PushCallData?
        waitForLinServiceAndRun(fcmData) {
            mLinphone = LinphoneService.instance?.provider
            if (mLinphone != null && fcmData != null) {
                if (LinphoneService.instance?.connectionStarted == false) {
                    mLinphone?.startConnection(fcmData)
                }
                mPushCallData = fcmData.copy(_isSupport = "f")
                resetView(mPushCallData)
                checkAndRequestCallPermissions()
                mLinphone?.setNativeVideoWindowId(binding.mVideoSip)

                mViewModel.start(mPushCallData)

                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
                    window.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
                }

                observeChanges()
                if (LinphoneService.instance?.isCallOk == true) {
                    setUiConnectionStatus(true)
                }
                setConnectedState(mLinphone?.isConnected() == true)
            } else {
                Timber.d("debug_dmm    call finishAndRemoveTask")
                finishAndRemoveTask()
            }

            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                useSpeaker = true
            } else {
                //включение громкой связи, если выставлен флаг в настройках домофона
                if (fcmData != null) {
                    if (mViewModel.mPreferenceStorage.addressOptions.getOption(fcmData.flatId).isSpeaker == true) {
                        useSpeaker = true
                    }
                }
            }
        }

        delegate?.extendConfig(binding)
    }

    private fun setupUi() {

        fragmentHasHeader = true
        lightNavBar = true

        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        windowInsetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        binding = ActivityIncomingCallBinding.inflate(layoutInflater)
        val view = binding.root
        setContentView(view)

        binding.mImageViewWrap.clipToOutline = true
    }

    private fun setUiConnectionStatus(isConnected: Boolean) {
        with(binding) {
            mCallButtons.setContentEnabled(isConnected)
            pbIncomingCall.isVisible = !isConnected
        }

        if (isConnected) {
            val isSipVideo = mLinphone?.isVideoCall() == true
            val ff = (mViewModel.eyeState.value ?: false) || hasWebRTC && (!isSipVideo || mPushCallData.image.isEmpty())
            Timber.d("debug_dmm  enableCallButtons set eyeState = $ff, isVideoCall=$isSipVideo")
            LinphoneService.instance?.provider?.pushCallData?.eyeState = ff
            mViewModel.eyeState.value = ff
        }
    }

    private fun initClickListeners() {
        with(binding) {
            ivFullscreenMinimalize.setOnClickListener {
                requestedOrientation =
                    if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
            }

            mSpeakerButton.setOnClickListener {
                mViewModel.routeAudioToValue(!mSpeakerButton.isSelected)
            }

            mOpenButton.setOnClickListener {
                stopRinging()
                openDoor()
            }

            val onAnswerClick = View.OnClickListener {
                stopRinging()
                answerCall()
            }
            mAnswerButton.setOnClickListener(onAnswerClick)
            mAnswerButtonSupport.setOnClickListener(onAnswerClick)

            mPeepholeButton.setOnClickListener {
                stopRinging()
                if (mLinphone?.isConnected() == false) {
                    val state = mViewModel.eyeState.value ?: false
                    mViewModel.eyeState.value = !state
                }
            }

            val onHangUpClick = View.OnClickListener {
                stopRinging()
                hangUp()
            }
            mHangUpButton.setOnClickListener(onHangUpClick)
            mHangUpButtonSupport.setOnClickListener(onHangUpClick)
        }
    }

    private fun waitForLinServiceAndRun(fcmCallData: PushCallData?, listener: listenerGeneric<LinphoneProvider>) {
        lifecycleScope.launch(Dispatchers.IO) {
            var doStartService = false
            if (!LinphoneService.isReady()) {
                doStartService = true
                startService(
                    Intent().setClass(this@IncomingCallActivity, LinphoneService::class.java).also { intent ->
                        if (fcmCallData?.stun?.isNotEmpty() == true) {
                            intent.putExtra(CALL_STUN, fcmCallData.stun)
                            intent.putExtra(CALL_STUN_TRANSPORT, fcmCallData.stun_transport ?: "udp")
                            intent.putExtra(CALL_TURN_USERNAME, fcmCallData.extension)
                            intent.putExtra(CALL_TURN_PASSWORD, fcmCallData.pass)
                        }
                    }
                )
            }
            val timestamp = System.currentTimeMillis()
            var failed = false
            while (!LinphoneService.isReady()) {
                if (System.currentTimeMillis() - timestamp > WAIT_FOR_LINPHONE) {
                    failed = true
                    break
                }
                delay(30L)
            }
            withContext(Dispatchers.Main) {
                if (failed) {
                    processFailedCall()
                } else {
                    if (doStartService) {
                        Timber.d("debug_dmm  Linphone service has started...")
                    }
                    LinphoneService.instance?.provider?.let {
                        listener(it)
                    }
                }
            }
        }
    }

    private fun hangUp() {
        stopRinging()
        LinphoneService.instance?.stopSelf()
    }

    private fun openDoor() {
        if (mLinphone?.isConnected() == true) {
            updateAnswerButtonsText(R.string.connecting)
            mLinphone?.sendDtmf()
        } else {
            mTryingToOpenDoor = true
            mLinphone?.acceptCallForDoor()
        }
    }

    private fun observeChanges() {
        mLinphone?.registrationState?.observe(this) { observeRegistrationState(it) }
        mLinphone?.callState?.observe(this) { observeCallState(it) }
        mLinphone?.dtmfIsSent?.observe(this) { setDoorState(it) }
        mLinphone?.finishCallActivity?.observe(
            this,
            EventObserver {
                Timber.d("debug_dmm    finishCallActivity")
                finishAndRemoveTask()
            }
        )
        mViewModel.localErrorsSink.observe(
            this,
            EventObserver { error ->
                showStandardAlert(this, error.status.messageId)
            }
        )
        mViewModel.eyeState.observe(
            this
        ) { enabled ->
            Timber.d("debug_dmm  eyeState observer call enablePeepholeVideo($enabled)")
            binding.mPeepholeButton.isSelected = enabled
            enablePeepholeVideo(enabled)
        }
        mViewModel.imageStringData.observe(
            this,
            EventObserver { string ->
                if (string.isEmpty() || !hasSnapshot || isFinishing || isDestroyed) {
                    return@EventObserver
                }
                Timber.d("debug_dmm  observe imageStringData url=$string")
                Glide.with(this)
                    .asBitmap()
                    .load(string)
                    .timeout(GLIDE_TIMEOUT_MS.toInt())
                    .dontAnimate()
                    .placeholder(binding.mPeekImageView.drawable)
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
                    .skipMemoryCache(true)
                    .listener(object : RequestListener<Bitmap> {
                        override fun onLoadFailed(
                            e: GlideException?,
                            model: Any?,
                            target: Target<Bitmap?>,
                            isFirstResource: Boolean
                        ): Boolean {
                            Timber.d("debug_webrtc    snapshot failed")
                            Timber.d("debug_webrtc    make mPeekImageView invisible imageStringData")
                            binding.mPeekImageView.isVisible = false
                            if (hasWebRTC) {
                                hasSnapshot = false
                                Timber.d("debug_dmm  imageStringData.observe set eyeState = true")
                                LinphoneService.instance?.provider?.pushCallData?.eyeState = true
                                mViewModel.eyeState.value = true
                            }
                            return false
                        }

                        override fun onResourceReady(
                            resource: Bitmap,
                            model: Any,
                            target: Target<Bitmap?>,
                            dataSource: DataSource,
                            isFirstResource: Boolean
                        ): Boolean {
                            Timber.d("debug_webrtc    make mPeekImageView visible onResourceReady")
                            binding.mPeekImageView.isVisible = true
                            return false
                        }
                    })
                    .into(binding.mPeekImageView)
            }
        )

        mViewModel.connected.observe(
            this,
            EventObserver {
                if (::mPushCallData.isInitialized && mPushCallData.isSupport) {
                    binding.mAnswerButtonSupport.isVisible = false
                } else {
                    binding.mAnswerButton.isVisible = false
                    binding.mSpeakerButton.isVisible = true
                }
            }
        )

        mViewModel.routeAudioTo.observe(
            this
        ) { useSpeaker ->
            binding.mSpeakerButton.isSelected = useSpeaker
            lifecycleScope.launch(Dispatchers.IO) {
                if (useSpeaker) {
                    mLinphone?.routeAudioToSpeaker()
                } else {
                    mLinphone?.routeAudioToEarpiece()
                }
            }
        }
    }

    private fun cancelNotification() {
        Timber.d("debug_dmm    cancelNotification")
        intent.extras?.getInt(NOTIFICATION_ID)?.let {
            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.cancel(it)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        @Suppress("DEPRECATION") val fcmData = intent.extras?.get(PUSH_DATA) as PushCallData?
        fcmData?.let {
            mPushCallData = it
            resetView(mPushCallData)
        }
    }

    private fun resetView(data: PushCallData) {
        mLinphone?.reset()
        setDoorState(false)
        isConnectedUiState = null
        lastPeepholeState = null
        binding.mStatusText.text = data.callerId
        if (data.isSupport) {
            binding.mIntercomCall.visibility = View.INVISIBLE
            binding.mSupportCall.visibility = View.VISIBLE
        } else {
            binding.mIntercomCall.visibility = View.VISIBLE
            binding.mSupportCall.visibility = View.INVISIBLE
        }
    }

    private fun setDoorState(opened: Boolean) {
        if (::mPushCallData.isInitialized && mPushCallData.isSupport) return

        if (opened) {
            doDelayed(
                {
                    mLinphone?.disconnect()
                    hangUp()
                },
                DOOR_OPEN_DELAY_MS
            )
        }

        binding.mOpenedButton.isVisible = opened
        binding.mHangUpButton.isGone = opened
        if (this::mPushCallData.isInitialized && mPushCallData.dtmf.isNotEmpty()) {
            binding.mOpenButton.isGone = opened
        }
    }

    private fun updateAnswerButtonsText(resId: Int) {
        binding.mAnswerButton.setText(resId)
        binding.mAnswerButtonSupport.setText(resId)
    }

    private fun updateHangUpButtonsText(resId: Int) {
        binding.mHangUpButton.setText(resId)
        binding.mHangUpButtonSupport.setText(resId)
    }

    private fun setAnswerButtonsSelected(isSelected: Boolean) {
        binding.mAnswerButton.isSelected = isSelected
        binding.mAnswerButtonSupport.isSelected = isSelected
    }

    private fun answerCall() {
        stopRinging()
        Timber.d("debug_dmm    answerCall")
        if (!binding.mAnswerButton.isSelected && mLinphone?.dtmfIsSent?.value == false) {
            setAnswerButtonsSelected(true)
            mLinphone?.acceptCall()
        }
    }

    private fun setConnectedState(connected: Boolean) {
        Timber.d("debug_dmm    call setConnectedState connected=$connected")
        if (isConnectedUiState == connected) {
            return
        }
        isConnectedUiState = connected

        if (connected) {
            val isSipVideo = mLinphone?.isVideoCall() == true
            val ff = hasWebRTC && !isSipVideo
            Timber.d("debug_dmm  setConnectedState isVideoCall=$isSipVideo, hasWebRTC=$hasWebRTC, set eyeState = $ff")
            LinphoneService.instance?.provider?.pushCallData?.eyeState = ff
            mViewModel.eyeState.value = ff
            if (isSipVideo) {
                Timber.d("debug_webrtc    answer the call with video in SIP")
                binding.mVideoSip.show(true)
                binding.mVideoSip.bringToFront()
            } else if (hasWebRTC) {
                Timber.d("debug_webrtc    answer the call with WebRTC video")
            }
        }

        switchCallClock(connected)
        updateHangUpButtonsText(if (connected) R.string.reject else R.string.ignore)
        updateAnswerButtonsText(if (connected) R.string.connected else R.string.answer)
        setAnswerButtonsSelected(connected)

        if (connected) {
            mViewModel.connectedChangeStateUiAudioToSpeaker()
        }
    }

    private fun enablePeepholeVideo(isEnabled: Boolean) {
        Timber.d("debug_dmm    call enablePeepholeVideo isEnabled=$isEnabled")
        val text = when {
            mLinphone?.isConnected() == true -> getString(R.string.call_talk)
            isEnabled -> getString(R.string.call_peek_on)
            ::mPushCallData.isInitialized && mPushCallData.isSupport -> mPushCallData.title
            else -> getString(R.string.call_on_domophone)
        }
        binding.mTitle.text = text
        binding.mPeepholeButton.isSelected = isEnabled

        if (lastPeepholeState == isEnabled) {
            return
        }
        lastPeepholeState = isEnabled

        mViewModel.setSlideShowEnabled(!hasWebRTC && isEnabled)

        if (hasWebRTC) {
            if (isEnabled) {
                startWebRTC()
            } else {
                Timber.d("debug_webrtc    make mPeekImageView visible enablePeepholeVideo")
                binding.mPeekImageView.visibility = View.VISIBLE

                stopWebRTC()
                Timber.d("debug_webrtc    make mWebRTCView invisible enablePeepholeVideo")
                binding.mWebRTCView.alpha = 0.0f
            }
        }
    }

    private fun switchCallClock(on: Boolean) {
        binding.mStatusText.show(!on)
        binding.mCallTimer.show(on)
        if (on) {
            binding.mCallTimer.base = SystemClock.elapsedRealtime() - 1000 * (mLinphone?.getCallDuration() ?: 0)
            binding.mCallTimer.start()
        } else {
            binding.mCallTimer.stop()
        }
    }

    private fun observeRegistrationState(it: CRegistrationState) {
        it.run {
            val textResId = when (state) {
                RegistrationState.Ok -> R.string.answer
                RegistrationState.Failed -> R.string.error
                RegistrationState.Progress -> R.string.connecting
                else -> R.string.answer
            }
            updateAnswerButtonsText(textResId)
            if (state == RegistrationState.None) {
                setAnswerButtonsSelected(false)
            }
            if (it.state == RegistrationState.Failed) {
                processFailedCall()
            }
        }
    }

    private fun observeCallState(it: CCallState) {
        val isSipVideo = mLinphone?.isVideoCall() == true
        Timber.d("debug_dmm    call observeCallState state=${it.state}, isVideoCall=$isSipVideo")
        it.run {
            when (state) {
                CallStateSimple.INCOMING -> {
                    Timber.d("debug_dmm  enable call buttons")
                    setUiConnectionStatus(true)
                    mViewModel.routeAudioToValue(useSpeaker)
                }
                CallStateSimple.OTHER_CONNECTED,
                CallStateSimple.CONNECTED,
                CallStateSimple.STREAMS_RUNNING -> {
                    stopRinging()
                    if (state == CallStateSimple.STREAMS_RUNNING) {
                        if (mTryingToOpenDoor) {
                            updateAnswerButtonsText(R.string.connecting)
                            mLinphone?.sendDtmf()
                        } else {
                            setConnectedState(true)
                        }
                    }
                }
                CallStateSimple.CONNECTING -> {
                    updateAnswerButtonsText(R.string.connecting)
                }
                CallStateSimple.ERROR -> {
                    stopRinging()
                    updateAnswerButtonsText(R.string.error)
                    processFailedCall()
                }
                CallStateSimple.END -> {
                    stopRinging()
                    finishAndRemoveTask()
                }
                CallStateSimple.IDLE -> {
                    setConnectedState(false)
                }
                CallStateSimple.PAUSED -> {
                }
            }
        }
    }

    override fun onResume() {
        Timber.d("debug_dmm    onResume")

        super.onResume()
        mSensorManager?.registerListener(this, mProximity, SensorManager.SENSOR_DELAY_NORMAL)

        LinphoneService.instance?.mCore?.calls?.let { calls ->
            if (calls.size > 0) {
                if (calls[0].state == Call.State.Pausing || calls[0].state == Call.State.Paused) {
                    Timber.d("debug_dmm    resume paused call")
                    calls[0].resume()
                    mViewModel.routeAudioTo.value?.let { v ->
                        mViewModel.routeAudioToValue(v)
                    }
                }
            }
        }
    }

    override fun onPause() {
        Timber.d("debug_dmm    onPause")

        super.onPause()
        mSensorManager?.unregisterListener(this)
        lifecycleScope.launch(Dispatchers.IO) {
            mLinphone?.routeAudioToEarpiece()
        }
        if (::mPushCallData.isInitialized) {
            LinphoneService.instance?.provider?.pushCallData?.eyeState = mViewModel.eyeState.value ?: false
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            stopRinging()
        }

        stopWebRTC()

        binding.mPeekImageView.setImageDrawable(null)
        frameBitmap?.let {
            if (!it.isRecycled) {
                it.recycle()
            }
        }
        frameBitmap = null

        super.onDestroy()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_PROXIMITY) {
            if (event.values[0] >= -SENSOR_SENSITIVITY && event.values[0] <= SENSOR_SENSITIVITY) {
                mViewModel.routeAudioToValue(false)
            }
        }
    }

    private fun checkAndRequestCallPermissions() {
        val permissionsList = ArrayList<String>()
        val recordAudio =
            packageManager.checkPermission(Manifest.permission.RECORD_AUDIO, packageName)

        if (recordAudio != PackageManager.PERMISSION_GRANTED) {
            permissionsList.add(Manifest.permission.RECORD_AUDIO)
        }
        if (permissionsList.isNotEmpty()) {
            val permissions: Array<String> = permissionsList.toTypedArray()
            ActivityCompat.requestPermissions(this, permissions, 0)
        }
    }

    private fun processFailedCall() {
        Timber.d("debug_dmm    call processFailedCall")

        LinphoneService.instance?.stopSelf()
        binding.pbIncomingCall.isVisible = false

        Timber.d("debug_dmm    call finishAndRemoveTask")
        finishAndRemoveTask()
    }

    companion object {
        const val NOTIFICATION_ID = "NOTIFICATION_ID"
        const val PUSH_DATA = "PUSH_DATA"
        const val WAIT_FOR_LINPHONE = 10_000
        const val SENSOR_SENSITIVITY = 4
        private const val GLIDE_TIMEOUT_MS = 5_000L
        private const val DOOR_OPEN_DELAY_MS = 3_000L
    }
}
