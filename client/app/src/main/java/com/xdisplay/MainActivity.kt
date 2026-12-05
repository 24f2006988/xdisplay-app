package com.xdisplay

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.util.Log
import android.hardware.display.DisplayManager
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class PressureCurve(val label: String, val gamma: Float) {
    LINEAR("Linear", 1.0f),
    SOFT("Soft", 0.65f),
    FIRM("Firm", 1.35f),
    HARD("Hard", 1.8f)
}

enum class BarrelButtonMapping(val label: String) {
    RIGHT_CLICK("Right click"),
    ERASER("Eraser")
}

enum class TouchMode(val label: String) {
    ALL_TOUCH("Touch and pen"),
    PEN_ONLY("Pen only"),
    TWO_FINGER_SCROLL("Two-finger scroll")
}

class MainActivity : Activity(), SurfaceHolder.Callback, View.OnTouchListener, View.OnGenericMotionListener {
    private lateinit var surfaceView: SurfaceView
    private lateinit var inkOverlayView: InkOverlayView
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var store: ConnectionStore
    private var target: Target = Target.USB
    private var targetHostId: String? = null
    private var pinUsed = ""
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastBackPress = 0L
    private var leaving = false
    private var aoaBridge: AoaBridge? = null
    private var usbReceiver: BroadcastReceiver? = null
    private var tetherRediscoveryActive = false
    private var disconnectedSinceMs = 0L
    private var lastTetherIfaceSpec: String? = null

    /**
     * Frame rate the host streams at and the panel is asked to run at: the panel's highest
     * refresh rate at its current size (144 Hz on the Pad 7). A stream below the panel's rate
     * makes it repeat frames unevenly, which reads as jitter.
     */
    private var reportedFps = 0
    private var backInvokedCallback: Any? = null
    private val streamSizeBuf = IntArray(2)
    private var streamWidth = 0
    private var streamHeight = 0
    private val videoRect = floatArrayOf(0f, 0f, 0f, 0f)
    private var lastAppliedVideoLeft = -1
    private var lastAppliedVideoTop = -1
    private var lastAppliedVideoWidth = -1
    private var lastAppliedVideoHeight = -1

    private fun currentDisplay(): Display? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.let { return it }
        }
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay?.let { return it }
        return (getSystemService(DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
    }

    /** Tells the host when the panel starts running faster than it was told (the PC follows). */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            val d = currentDisplay() ?: return
            if (displayId != d.displayId) return
            val now = DeviceCapabilities.snapRefreshRate(d.refreshRate)
            // Only upward: the panel idles at lower rates when the picture is still, and the
            // PC's monitor must not be switched back and forth for that.
            if (reportedFps in 1 until now) {
                reportedFps = now
                NativeEngine.updateStreamSettings(now, 0)
            }
        }
    }

    private val panelFps: Float by lazy {
        val disp = currentDisplay() ?: return@lazy 60f
        val size = disp.mode
        val best = disp.supportedModes
            .filter { it.physicalWidth == size.physicalWidth && it.physicalHeight == size.physicalHeight }
            .maxOfOrNull { it.refreshRate } ?: disp.refreshRate
        DeviceCapabilities.snapRefreshRate(minOf(best, MAX_STREAM_FPS)).toFloat()
    }

    // Client-side viewport: the decoded video is scaled/translated locally, so zoom costs no
    // bandwidth or latency. Input is mapped back through the inverse transform before it is
    // sent to Windows, so taps and pen strokes land where they appear on the zoomed picture.
    private var zoomScale = 1f
    private var panX = 0f
    private var panY = 0f
    private var pinchZoomEnabled = true

    // Pen & Touch settings (Feature #3, #2, #4, #10)
    private var touchMode = TouchMode.ALL_TOUCH
    private var penOnlyMode = false
    private var currentPressureCurve = PressureCurve.LINEAR
    private var barrelMapping = BarrelButtonMapping.RIGHT_CLICK
    private var inkMode = InkOverlayView.InkMode.FADE
    private var scrollPrevY = 0f
    private var currentFps = 120
    private var currentBitrateKbps = NativeEngine.BITRATE_AUTO

    private fun setPressureCurve(curve: PressureCurve) {
        currentPressureCurve = curve
        inkOverlayView.pressureCurveName = curve.label
    }

    private fun cyclePressureCurve(): String {
        val values = PressureCurve.values()
        currentPressureCurve = values[(currentPressureCurve.ordinal + 1) % values.size]
        return currentPressureCurve.label
    }

    private fun cycleBarrelMapping(): String {
        val values = BarrelButtonMapping.values()
        barrelMapping = values[(barrelMapping.ordinal + 1) % values.size]
        return barrelMapping.label
    }

    private fun cycleInkMode(): InkOverlayView.InkMode {
        val values = InkOverlayView.InkMode.values()
        inkMode = values[(inkMode.ordinal + 1) % values.size]
        inkOverlayView.inkMode = inkMode
        return inkMode
    }

    private fun applyPressureCurve(rawPressure: Float): Float =
        InputMath.applyPressureCurve(rawPressure, currentPressureCurve)

    // Two-finger gesture & overlay UI touch capture state
    private var uiTouchConsumed = false
    private var twoFingerScrollActive = false
    private var gestureActive = false
    private var gestureNeedsAnchor = false
    private var anchorSpan = 1f
    private var anchorFocusX = 0f
    private var anchorFocusY = 0f
    private var anchorScale = 1f
    private var anchorPanX = 0f
    private var anchorPanY = 0f
    private var gestureStartTime = 0L
    private var gestureTravel = 0f
    private var lastTwoFingerTapTime = 0L

    private val statusUpdateRunnable = object : Runnable {
        override fun run() {
            if (::inkOverlayView.isInitialized) {
                val prevStatus = inkOverlayView.linkStatus
                val status = NativeEngine.getConnectionStatus()
                inkOverlayView.linkStatus = status
                inkOverlayView.packetsSent = NativeEngine.getSentPacketsCount()
                inkOverlayView.rttUs = NativeEngine.getRoundTripLatencyUs()
                if (status != prevStatus || inkOverlayView.showHud || status != NativeEngine.STATUS_CONNECTED) {
                    inkOverlayView.invalidate()
                }
                persistNewCredential()
                if (NativeEngine.getStreamSize(streamSizeBuf)) {
                    if (streamSizeBuf[0] != streamWidth || streamSizeBuf[1] != streamHeight) {
                        streamWidth = streamSizeBuf[0]
                        streamHeight = streamSizeBuf[1]
                        syncVideoSurfaceLayout()
                    }
                }
                if (status == NativeEngine.STATUS_CONNECTED) {
                    disconnectedSinceMs = 0L
                    stopTetherRediscovery()
                } else if (status == NativeEngine.STATUS_NEEDS_PIN || status == NativeEngine.STATUS_AUTH_FAILED ||
                    status == NativeEngine.STATUS_TAKEN_OVER) {
                    stopTetherRediscovery()
                    returnToConnect(status)
                    return
                } else if (target.isUsbTether && targetHostId != null) {
                    maybeRediscoverUsbTetherHost()
                }
            }
            handler.postDelayed(this, 250)
        }
    }

    /**
     * Android 11+ randomizes the USB tethering subnet whenever USB tethering is toggled off and on.
     * If our USB-tethered link drops, probe active interfaces until the same PC (`targetHostId`)
     * reappears on its new USB IP, then seamlessly reconnect.
     */
    private fun maybeRediscoverUsbTetherHost() {
        val now = SystemClock.elapsedRealtime()
        if (disconnectedSinceMs == 0L) {
            disconnectedSinceMs = now
            return
        }
        if (now - disconnectedSinceMs < TETHER_REDISCOVERY_DELAY_MS) return

        val ifaces = NetworkUtils.activeInterfaces()
        val spec = NetworkUtils.toNativeSpec(ifaces)
        if (spec != lastTetherIfaceSpec) {
            lastTetherIfaceSpec = spec
            NativeEngine.setDiscoveryInterfaces(spec)
        }
        if (!tetherRediscoveryActive) {
            tetherRediscoveryActive = true
            NativeEngine.startDiscovery()
        }
        val expectedId = targetHostId ?: return
        val snapshot = NativeEngine.getDiscoveredHosts()
        for (line in snapshot.lineSequence()) {
            val parts = line.split('|')
            if (parts.size < 5) continue
            val ip = parts[0]
            val port = parts[1].toIntOrNull() ?: continue
            val name = parts[2]
            val hostId = parts[3]
            val isUsb = parts[4] == "usb"
            if (isUsb && hostId == expectedId && (ip != target.host || port != target.port)) {
                Log.i("MainActivity", "USB Tethering PC moved to $ip:$port; reconnecting automatically")
                target = Target(ip, port, name, isUsbTether = true)
                store.lastTarget = target
                inkOverlayView.targetLabel = target.label
                disconnectedSinceMs = 0L
                stopTetherRediscovery()
                startNativeClient()
                return
            }
        }
    }

    private fun stopTetherRediscovery() {
        if (tetherRediscoveryActive) {
            tetherRediscoveryActive = false
            lastTetherIfaceSpec = null
            NativeEngine.stopDiscovery()
        }
    }

    /** A completed pairing hands over the secret once; losing it would force re-pairing. */
    private fun persistNewCredential() {
        val credential = NativeEngine.takeNewCredential()
        if (credential.isNotEmpty()) {
            store.saveCredential(credential)
            val id = credential.substringBefore(':', "")
            if (id.isNotEmpty()) targetHostId = id
            // The one-time PIN has been consumed; future reconnects must resume with the stored secret.
            pinUsed = ""
        }
    }

    /** Goes back to the connection picker, explaining why when the PC refused us. */
    private fun returnToConnect(status: Int?) {
        if (leaving) return
        leaving = true
        stopTetherRediscovery()
        aoaBridge?.close()
        aoaBridge = null
        val message = if (status != null) NativeEngine.getLastError() else null
        val needPin = status == NativeEngine.STATUS_NEEDS_PIN ||
            (status == NativeEngine.STATUS_AUTH_FAILED && pinUsed.isNotEmpty())
        NativeEngine.stopClient()
        startActivity(
            InternalIntents.mark(Intent(this, ConnectActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(ConnectActivity.EXTRA_MESSAGE, message)
                .putExtra(ConnectActivity.EXTRA_ERROR, status == NativeEngine.STATUS_AUTH_FAILED)
                .putExtra(ConnectActivity.EXTRA_NEED_PIN, needPin)
                .putExtra(ConnectActivity.EXTRA_HOST, target.host)
                .putExtra(ConnectActivity.EXTRA_PORT, target.port)
                .putExtra(ConnectActivity.EXTRA_NAME, NativeEngine.getHostName().ifEmpty { target.name })
                .putExtra(ConnectActivity.EXTRA_HOST_ID, targetHostId)
                .putExtra(ConnectActivity.EXTRA_USB_TETHER, target.isUsbTether)
                .putExtra(ConnectActivity.EXTRA_NO_AUTO_CONNECT, status == null)
        )
        finish()
    }

    /** Wi-Fi power saving adds tens of milliseconds of jitter; hold the radio awake while streaming over Wi-Fi. */
    @Suppress("DEPRECATION")
    private fun updateWifiLock() {
        releaseWifiLock()
        if (target.isUsb || target.isUsbTether) return
        val wifi = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager ?: return
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wifi.createWifiLock(mode, "xdisplay-stream").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWifiLock() {
        wifiLock?.takeIf { it.isHeld }?.release()
        wifiLock = null
    }

    /**
     * Starts (or restarts) the link for the target in [intent]. Launching with no target, for
     * example from `adb shell am start`, means USB, so the cable workflow is unchanged.
     */
    private fun connectFrom(intent: Intent) {
        // A network target and PIN are accepted only from our own ConnectActivity: this activity
        // is exported, and another app must not be able to point it at a PC it controls.
        val internal = InternalIntents.isInternal(intent)
        if (!internal && (intent.hasExtra(EXTRA_HOST) || intent.hasExtra(EXTRA_PIN))) {
            Log.w("MainActivity", "Ignoring connection extras from an external caller")
        }
        val host = if (internal) intent.getStringExtra(EXTRA_HOST) else null
        val explicitNetworkHost = host != null && host != Target.USB_HOST

        val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager
        val explicitAccessory: UsbAccessory? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }
        // Only fall back to an attached USB accessory when the user did not explicitly pick a Wi-Fi host.
        val accessory: UsbAccessory? = explicitAccessory
            ?: if (!explicitNetworkHost) usbManager?.accessoryList?.firstOrNull() else null

        aoaBridge?.close()
        aoaBridge = null

        target = if (accessory != null && usbManager != null) {
            try {
                val bridge = AoaBridge(usbManager, accessory) {
                    handler.post {
                        if (!leaving) {
                            Log.i("MainActivity", "AOA bridge closed; returning to connect screen")
                            returnToConnect(null)
                        }
                    }
                }
                aoaBridge = bridge
                Log.i("MainActivity", "AOA Direct USB mode initialized on port ${bridge.port}")
                Target("127.0.0.1", bridge.port, "Direct USB (Plug & Play)")
            } catch (e: Exception) {
                Log.e("MainActivity", "Failed to start AOA bridge: ${e.message}; falling back to default USB")
                Target.USB
            }
        } else if (host != null) {
            Target(
                host,
                intent.getIntExtra(EXTRA_PORT, Target.DEFAULT_PORT),
                intent.getStringExtra(EXTRA_NAME) ?: host,
                intent.getBooleanExtra(EXTRA_USB_TETHER, false)
            )
        } else {
            Target.USB
        }
        targetHostId = if (internal) intent.getStringExtra(EXTRA_HOST_ID) ?: store.lastHostId else null
        pinUsed = if (internal) intent.getStringExtra(EXTRA_PIN) ?: "" else ""
        leaving = false
        disconnectedSinceMs = 0L
        stopTetherRediscovery()

        inkOverlayView.targetLabel = target.label
        inkOverlayView.isUsbLink = target.isUsb
        inkOverlayView.isUsbTetherLink = target.isUsbTether
        updateWifiLock()
        startNativeClient()
    }

    private fun startNativeClient() {
        val metrics = resources.displayMetrics
        val disp = currentDisplay()
        val (rawW, rawH) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val panel = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            disp?.getRealMetrics(panel)
            if (panel.widthPixels > 0 && panel.heightPixels > 0) {
                Pair(panel.widthPixels, panel.heightPixels)
            } else {
                Pair(metrics.widthPixels, metrics.heightPixels)
            }
        }
        val (panelW, panelH) = DeviceCapabilities.normalizeLandscapeSize(rawW, rawH)
        val refreshRate = DeviceCapabilities.snapRefreshRate(disp?.refreshRate ?: 60f)
        reportedFps = refreshRate
        currentFps = when {
            refreshRate >= 140 -> 144
            refreshRate >= 115 -> 120
            refreshRate >= 85 -> 90
            else -> 60
        }

        // Input is sent normalized, so a smaller stream only changes sharpness, never touch mapping.
        val (reqWidth, reqHeight) = DecoderCaps.fitPanel(panelW, panelH)
        val caps = DeviceCapabilities.probe(reqWidth, reqHeight, refreshRate)
        NativeEngine.setDeviceCapabilities(caps.supportsHardwareHevc, caps.maxDecodingPixelRate)
        if (::inkOverlayView.isInitialized) {
            inkOverlayView.supportsHardwareHevc = caps.supportsHardwareHevc
            inkOverlayView.selectedFps = currentFps
        }

        NativeEngine.startClient(
            host = target.host,
            port = target.port,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}",
            screenWidth = reqWidth,
            screenHeight = reqHeight,
            maxRefreshRate = refreshRate,
            dpi = metrics.densityDpi,
            supportsStylus = true,
            clientId = store.clientId,
            pin = pinUsed,
            credentials = store.credentials
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        connectFrom(intent)
    }

    private fun handleBackAction() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackPress < BACK_CONFIRM_MS) {
            returnToConnect(null)
        } else {
            lastBackPress = now
            Toast.makeText(this, "Swipe back again to change connection", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Back is guarded: an edge swipe while drawing must not drop the connection")
    override fun onBackPressed() {
        handleBackAction()
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            val decor = window.peekDecorView() ?: window.decorView
            val ctrl = decor.windowInsetsController ?: runCatching { window.insetsController }.getOrNull()
            ctrl?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveMode()
        syncVideoSurfaceLayout(force = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ConnectionStore(this)

        val usbFilter = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        usbReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == UsbManager.ACTION_USB_ACCESSORY_DETACHED) {
                    val detached: UsbAccessory? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
                    }
                    if (detached == null || detached == aoaBridge?.accessory) {
                        Log.i("MainActivity", "USB accessory detached; returning to connect screen")
                        Toast.makeText(this@MainActivity, "USB cable disconnected", Toast.LENGTH_SHORT).show()
                        returnToConnect(null)
                    }
                }
            }
        }
        // ACCESSORY_DETACHED is a protected system broadcast; it reaches non-exported receivers.
        ContextCompat.registerReceiver(this, usbReceiver, usbFilter, ContextCompat.RECEIVER_NOT_EXPORTED)

        // Keep screen awake & full immersive fullscreen mode
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                or WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        // Draw under the camera cutout so the video covers the full panel and matches what the host streams.
        window.attributes = window.attributes.apply {
            preferredRefreshRate = panelFps
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { handleBackAction() }
            backInvokedCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }

        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        NativeEngine.initNativeLogging()

        val rootLayout = FrameLayout(this)

        surfaceView = SurfaceView(this).apply {
            setZOrderMediaOverlay(true)
            holder.addCallback(this@MainActivity)
            pivotX = 0f
            pivotY = 0f
        }

        inkOverlayView = InkOverlayView(this).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnTouchListener(this@MainActivity)
            setOnGenericMotionListener(this@MainActivity)
            pinchZoomEnabled = this@MainActivity.pinchZoomEnabled
            onTogglePinchMode = {
                this@MainActivity.pinchZoomEnabled = !this@MainActivity.pinchZoomEnabled
                if (!this@MainActivity.pinchZoomEnabled) resetZoom()
                this@MainActivity.pinchZoomEnabled
            }
            onResetZoom = { resetZoom() }

            penOnlyMode = this@MainActivity.penOnlyMode
            onTogglePenOnly = {
                this@MainActivity.penOnlyMode = !this@MainActivity.penOnlyMode
                this@MainActivity.touchMode = if (this@MainActivity.penOnlyMode) TouchMode.PEN_ONLY else TouchMode.ALL_TOUCH
                this@MainActivity.inkOverlayView.currentTouchMode = this@MainActivity.touchMode
                this@MainActivity.twoFingerScrollActive = false
                this@MainActivity.gestureActive = false
                this@MainActivity.penOnlyMode
            }

            pressureCurveName = this@MainActivity.currentPressureCurve.label
            onCyclePressureCurve = {
                this@MainActivity.cyclePressureCurve()
            }

            barrelMappingName = this@MainActivity.barrelMapping.label
            onCycleBarrelMapping = {
                this@MainActivity.cycleBarrelMapping()
            }

            inkMode = this@MainActivity.inkMode
            onCycleInkMode = {
                this@MainActivity.cycleInkMode()
            }

            onSendKeyEvent = { vkCode, action, modifiers ->
                NativeEngine.sendKeyEvent(vkCode, action, modifiers)
            }

            currentTouchMode = this@MainActivity.touchMode
            onSelectTouchMode = { mode ->
                this@MainActivity.touchMode = mode
                this@MainActivity.penOnlyMode = (mode == TouchMode.PEN_ONLY)
                this@MainActivity.inkOverlayView.penOnlyMode = this@MainActivity.penOnlyMode
                this@MainActivity.inkOverlayView.currentTouchMode = mode
                this@MainActivity.twoFingerScrollActive = false
                this@MainActivity.gestureActive = false
            }

            onSetPressureCurve = { curve ->
                this@MainActivity.setPressureCurve(curve)
            }

            onApplyStreamSettings = { fps, bitrateKbps ->
                this@MainActivity.currentFps = fps
                this@MainActivity.currentBitrateKbps = bitrateKbps
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val surf = surfaceView.holder.surface
                    if (surf != null && surf.isValid) {
                        runCatching {
                            surf.setFrameRate(fps.toFloat(), android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                        }
                    }
                }
                NativeEngine.updateStreamSettings(fps, bitrateKbps)
            }
        }

        rootLayout.addView(
            surfaceView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        rootLayout.addView(
            inkOverlayView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        inkOverlayView.bringToFront()

        setContentView(rootLayout)
        applyImmersiveMode()

        connectFrom(intent)
    }

    override fun onStart() {
        super.onStart()
        updateWifiLock()
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, handler)
        if (::inkOverlayView.isInitialized) {
            inkOverlayView.setVsyncActive(true)
        }
        handler.post(statusUpdateRunnable)
    }

    override fun onPause() {
        super.onPause()
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        if (::inkOverlayView.isInitialized) {
            inkOverlayView.setVsyncActive(false)
        }
        handler.removeCallbacks(statusUpdateRunnable)
        stopTetherRediscovery()
        persistNewCredential()
    }

    override fun onStop() {
        super.onStop()
        releaseWifiLock()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (backInvokedCallback as? OnBackInvokedCallback)?.let { cb ->
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
            }
            backInvokedCallback = null
        }
        stopTetherRediscovery()
        usbReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) {}
            usbReceiver = null
        }
        aoaBridge?.close()
        aoaBridge = null
        super.onDestroy()
        persistNewCredential()
        releaseWifiLock()
        NativeEngine.stopClient()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        // Without this the panel idles at its adaptive minimum (50 Hz seen on the Pad 7) and the
        // 120 fps stream is presented unevenly, which reads as jitter.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { holder.surface.setFrameRate(panelFps, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
        }
        NativeEngine.setSurface(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        syncVideoSurfaceLayout(force = true)
        applyViewport()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        NativeEngine.setSurface(null)
    }

    private fun syncVideoSurfaceLayout(force: Boolean = false) {
        if (!::inkOverlayView.isInitialized || !::surfaceView.isInitialized) return
        val viewW = inkOverlayView.width.toFloat()
        val viewH = inkOverlayView.height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        InputMath.computeVideoRect(viewW, viewH, streamWidth, streamHeight, videoRect)
        val left = videoRect[0].roundToInt()
        val top = videoRect[1].roundToInt()
        val targetW = (videoRect[2] - videoRect[0]).roundToInt().coerceAtLeast(1)
        val targetH = (videoRect[3] - videoRect[1]).roundToInt().coerceAtLeast(1)

        if (force || left != lastAppliedVideoLeft || top != lastAppliedVideoTop ||
            targetW != lastAppliedVideoWidth || targetH != lastAppliedVideoHeight
        ) {
            lastAppliedVideoLeft = left
            lastAppliedVideoTop = top
            lastAppliedVideoWidth = targetW
            lastAppliedVideoHeight = targetH
            val lp = (surfaceView.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(targetW, targetH)
            if (lp.width != targetW || lp.height != targetH || lp.leftMargin != left || lp.topMargin != top) {
                lp.width = targetW
                lp.height = targetH
                lp.leftMargin = left
                lp.topMargin = top
                surfaceView.layoutParams = lp
            }
            inkOverlayView.setVideoBounds(left.toFloat(), top.toFloat(), targetW.toFloat(), targetH.toFloat())
            applyViewport()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Viewport (pinch-zoom / pan)
    // ---------------------------------------------------------------------------------------

    private fun activeVideoW(viewW: Float): Float {
        val vw = videoRect[2] - videoRect[0]
        return if (vw > 1f) vw else viewW
    }

    private fun activeVideoH(viewH: Float): Float {
        val vh = videoRect[3] - videoRect[1]
        return if (vh > 1f) vh else viewH
    }

    /** Screen X on the tablet -> normalized X on the Windows display, through the zoom and video rect. */
    private fun toNormX(x: Float, width: Float): Float =
        InputMath.screenToNorm(x, 0f, videoRect[0], videoRect[1], activeVideoW(width), activeVideoH(width), zoomScale, panX, panY).first

    private fun toNormY(y: Float, height: Float): Float =
        InputMath.screenToNorm(0f, y, videoRect[0], videoRect[1], activeVideoW(height), activeVideoH(height), zoomScale, panX, panY).second

    private fun applyViewport() {
        val w = inkOverlayView.width.toFloat().let { if (it > 0f) it else surfaceView.width.toFloat() }
        val h = inkOverlayView.height.toFloat().let { if (it > 0f) it else surfaceView.height.toFloat() }
        if (w <= 0f || h <= 0f) return

        zoomScale = zoomScale.coerceIn(1f, MAX_ZOOM)
        // Keep the picture covering the whole screen: no black gaps at the edges.
        panX = panX.coerceIn(w - w * zoomScale, 0f)
        panY = panY.coerceIn(h - h * zoomScale, 0f)

        surfaceView.scaleX = zoomScale
        surfaceView.scaleY = zoomScale
        surfaceView.translationX = panX + videoRect[0] * (zoomScale - 1f)
        surfaceView.translationY = panY + videoRect[1] * (zoomScale - 1f)

        inkOverlayView.setViewport(zoomScale, panX, panY)
    }

    private fun resetZoom() {
        zoomScale = 1f
        panX = 0f
        panY = 0f
        inkOverlayView.clearCanvas()
        applyViewport()
    }

    private fun anchorGesture(event: MotionEvent, skipIndex: Int = -1) {
        val idx = twoPointerIndices(event, skipIndex) ?: return
        val (a, b) = idx
        anchorSpan = hypot(event.getX(a) - event.getX(b), event.getY(a) - event.getY(b)).coerceAtLeast(1f)
        anchorFocusX = (event.getX(a) + event.getX(b)) / 2f
        anchorFocusY = (event.getY(a) + event.getY(b)) / 2f
        anchorScale = zoomScale
        anchorPanX = panX
        anchorPanY = panY
        gestureNeedsAnchor = false
    }

    private fun twoPointerIndices(event: MotionEvent, skipIndex: Int): Pair<Int, Int>? {
        var first = -1
        for (i in 0 until event.pointerCount) {
            if (i == skipIndex) continue
            if (first < 0) first = i else return Pair(first, i)
        }
        return null
    }

    private fun updateGesture(event: MotionEvent) {
        if (gestureNeedsAnchor) {
            anchorGesture(event)
            return
        }
        val (a, b) = twoPointerIndices(event, -1) ?: return
        val span = hypot(event.getX(a) - event.getX(b), event.getY(a) - event.getY(b))
        val focusX = (event.getX(a) + event.getX(b)) / 2f
        val focusY = (event.getY(a) + event.getY(b)) / 2f

        gestureTravel = maxOf(
            gestureTravel,
            hypot(focusX - anchorFocusX, focusY - anchorFocusY),
            abs(span - anchorSpan)
        )

        // Keep the content point that was under the fingers' midpoint under it while
        // scaling, and let the midpoint's movement pan the view.
        val newScale = (anchorScale * span / anchorSpan).coerceIn(1f, MAX_ZOOM)
        val contentX = (anchorFocusX - anchorPanX) / anchorScale
        val contentY = (anchorFocusY - anchorPanY) / anchorScale
        zoomScale = newScale
        panX = focusX - contentX * newScale
        panY = focusY - contentY * newScale
        applyViewport()
    }

    private fun endGesture(eventTime: Long) {
        gestureActive = false
        if (zoomScale < 1.05f) resetZoom()

        // Two-finger double-tap resets zoom.
        val density = resources.displayMetrics.density
        val wasTap = eventTime - gestureStartTime < TAP_MAX_MS && gestureTravel < TAP_SLOP_DP * density
        if (wasTap) {
            if (eventTime - lastTwoFingerTapTime < DOUBLE_TAP_MS) {
                resetZoom()
                lastTwoFingerTapTime = 0L
            } else {
                lastTwoFingerTapTime = eventTime
            }
        }
    }

    private fun cancelActiveFinger(event: MotionEvent, index: Int, width: Float, height: Float) {
        val id = event.getPointerId(index)
        val x = event.getX(index)
        val y = event.getY(index)
        inkOverlayView.processSample(id, MotionEvent.ACTION_CANCEL, MotionEvent.TOOL_TYPE_FINGER, x, y, 0f, 0f, 0f)
        NativeEngine.sendPointerEvent(
            pointerId = id,
            action = 6, // actions::CANCEL
            toolType = MotionEvent.TOOL_TYPE_FINGER,
            normX = toNormX(x, width),
            normY = toNormY(y, height),
            pressure = 0f,
            tiltX = 0f,
            tiltY = 0f,
            buttons = 0,
            timestampUs = event.eventTime * 1000L
        )
    }

    /**
     * Consumes two-finger gestures for local zoom. Returns true when the event must not be
     * forwarded to Windows.
     */
    private fun handleZoomGesture(event: MotionEvent, width: Float, height: Float): Boolean {
        val masked = event.actionMasked

        if (!gestureActive) {
            if (!pinchZoomEnabled || masked != MotionEvent.ACTION_POINTER_DOWN || event.pointerCount != 2) {
                return false
            }
            if (event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER ||
                event.getToolType(1) != MotionEvent.TOOL_TYPE_FINGER) {
                return false
            }

            // The first finger's DOWN already reached Windows: cancel it so the gesture
            // does not turn into a click or drag on the desktop.
            if (!penOnlyMode) {
                val first = if (event.actionIndex == 0) 1 else 0
                cancelActiveFinger(event, first, width, height)
            }

            // Local ink is drawn in screen space; once the picture moves it no longer lines up.
            inkOverlayView.clearCanvas()

            gestureActive = true
            gestureStartTime = event.eventTime
            gestureTravel = 0f
            anchorGesture(event)
            return true
        }

        when (masked) {
            MotionEvent.ACTION_POINTER_DOWN -> anchorGesture(event)
            MotionEvent.ACTION_MOVE -> if (event.pointerCount >= 2) updateGesture(event)
            MotionEvent.ACTION_POINTER_UP -> {
                // Re-anchor on the remaining pair so the view does not jump.
                if (event.pointerCount > 2) anchorGesture(event, event.actionIndex) else gestureNeedsAnchor = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endGesture(event.eventTime)
        }
        return true
    }

    // ---------------------------------------------------------------------------------------
    // Input forwarding
    // ---------------------------------------------------------------------------------------

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        v.requestUnbufferedDispatch(event)
        val width = v.width.toFloat()
        val height = v.height.toFloat()
        if (width <= 0f || height <= 0f) return false

        val actionMasked = event.actionMasked

        // Swallow the entire gesture once the overlay UI consumes ACTION_DOWN so trailing
        // MOVE/UP events never leak through to Windows as phantom taps behind HUD buttons.
        if (uiTouchConsumed) {
            if (actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL) {
                uiTouchConsumed = false
            }
            return true
        }

        // Check button clicks (Clear / Toggle HUD / Pinch mode / Minimap)
        if (actionMasked == MotionEvent.ACTION_DOWN && !gestureActive && !twoFingerScrollActive) {
            if (inkOverlayView.handleButtonTouch(event.x, event.y)) {
                uiTouchConsumed = true
                return true
            }
        }

        if (touchMode == TouchMode.TWO_FINGER_SCROLL) {
            if (!twoFingerScrollActive && actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount >= 2) {
                val isTwoFingers = event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER &&
                    event.getToolType(1) == MotionEvent.TOOL_TYPE_FINGER
                if (isTwoFingers) {
                    val first = if (event.actionIndex == 0) 1 else 0
                    cancelActiveFinger(event, first, width, height)
                    twoFingerScrollActive = true
                    scrollPrevY = (event.getY(0) + event.getY(1)) / 2f
                    inkOverlayView.clearCanvas()
                    return true
                }
            }
            if (twoFingerScrollActive) {
                when (actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount >= 2) {
                        scrollPrevY = (event.getY(0) + event.getY(1)) / 2f
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        // Re-anchor on the remaining pair so lifting one of 3 fingers never jumps.
                        val pair = twoPointerIndices(event, event.actionIndex)
                        if (pair != null) {
                            scrollPrevY = (event.getY(pair.first) + event.getY(pair.second)) / 2f
                        }
                    }
                    MotionEvent.ACTION_MOVE -> if (event.pointerCount >= 2) {
                        val xMid = (event.getX(0) + event.getX(1)) / 2f
                        val yMid = (event.getY(0) + event.getY(1)) / 2f
                        val deltaY = yMid - scrollPrevY
                        if (abs(deltaY) >= 2f) {
                            NativeEngine.sendScrollEventAt(toNormX(xMid, width), toNormY(yMid, height), deltaY / 12f)
                            scrollPrevY = yMid
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> twoFingerScrollActive = false
                }
                return true
            }
        }

        if (handleZoomGesture(event, width, height)) {
            return true
        }

        val historySize = event.historySize
        val pointerCount = event.pointerCount
        var sentSample = false

        // 1. Process historical high-rate stylus / touch samples (120Hz - 240Hz digitizer pacing)
        for (h in 0 until historySize) {
            val histTimeUs = event.getHistoricalEventTime(h) * 1000L
            for (p in 0 until pointerCount) {
                val toolType = event.getToolType(p)
                if (penOnlyMode && toolType == MotionEvent.TOOL_TYPE_FINGER) {
                    continue
                }
                val tiltRad = event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, p, h)
                val orientRad = event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, p, h)
                forwardPointerSample(
                    pointerId = event.getPointerId(p),
                    overlayAction = MotionEvent.ACTION_MOVE,
                    nativeAction = 1, // actions::MOVE
                    toolType = toolType,
                    buttonState = event.buttonState,
                    x = event.getHistoricalX(p, h),
                    y = event.getHistoricalY(p, h),
                    rawPressure = event.getHistoricalPressure(p, h),
                    tiltRad = tiltRad,
                    orientRad = orientRad,
                    width = width,
                    height = height,
                    timestampUs = histTimeUs,
                    invalidateNow = false
                )
                sentSample = true
            }
        }

        // 2. Process current sample
        val actionIndex = event.actionIndex
        val action = when (actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> 0 // DOWN
            MotionEvent.ACTION_MOVE -> 1 // MOVE
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> 2 // UP
            MotionEvent.ACTION_HOVER_ENTER -> 3 // HOVER_ENTER
            MotionEvent.ACTION_HOVER_MOVE -> 4 // HOVER_MOVE
            MotionEvent.ACTION_HOVER_EXIT -> 5 // HOVER_EXIT
            MotionEvent.ACTION_CANCEL -> 6 // CANCEL (Palm rejection)
            else -> 1 // Default to MOVE
        }

        val eventTimeUs = event.eventTime * 1000L

        for (p in 0 until pointerCount) {
            if ((actionMasked == MotionEvent.ACTION_POINTER_DOWN || actionMasked == MotionEvent.ACTION_POINTER_UP)
                && p != actionIndex) {
                continue
            }

            val toolType = event.getToolType(p)
            if (penOnlyMode && toolType == MotionEvent.TOOL_TYPE_FINGER) {
                continue
            }

            forwardPointerSample(
                pointerId = event.getPointerId(p),
                overlayAction = actionMasked,
                nativeAction = action,
                toolType = toolType,
                buttonState = event.buttonState,
                x = event.getX(p),
                y = event.getY(p),
                rawPressure = event.getPressure(p),
                tiltRad = event.getAxisValue(MotionEvent.AXIS_TILT, p),
                orientRad = event.getAxisValue(MotionEvent.AXIS_ORIENTATION, p),
                width = width,
                height = height,
                timestampUs = eventTimeUs,
                invalidateNow = false
            )
            sentSample = true
        }

        if (sentSample) {
            inkOverlayView.invalidate()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
        return true
    }

    private fun forwardPointerSample(
        pointerId: Int,
        overlayAction: Int,
        nativeAction: Int,
        toolType: Int,
        buttonState: Int,
        x: Float,
        y: Float,
        rawPressure: Float,
        tiltRad: Float,
        orientRad: Float,
        width: Float,
        height: Float,
        timestampUs: Long,
        invalidateNow: Boolean = true
    ) {
        val (tiltX, tiltY) = InputMath.sphericalTiltToCartesian(tiltRad, orientRad)

        var effectiveToolType = toolType
        var effectiveButtons = buttonState
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        val barrelMask = MotionEvent.BUTTON_STYLUS_PRIMARY or
            MotionEvent.BUTTON_STYLUS_SECONDARY or
            MotionEvent.BUTTON_SECONDARY
        val hasBarrel = isStylus && (buttonState and barrelMask) != 0
        if (hasBarrel) {
            when (barrelMapping) {
                BarrelButtonMapping.RIGHT_CLICK -> effectiveButtons = 0x02
                BarrelButtonMapping.ERASER -> effectiveToolType = MotionEvent.TOOL_TYPE_ERASER
            }
        }

        val pressure = when (effectiveToolType) {
            MotionEvent.TOOL_TYPE_STYLUS -> applyPressureCurve(rawPressure)
            MotionEvent.TOOL_TYPE_FINGER -> {
                if (rawPressure > 0f) rawPressure
                else if (nativeAction == 0 || nativeAction == 1) 1f
                else 0f
            }
            else -> rawPressure
        }

        inkOverlayView.processSample(
            pointerId = pointerId,
            action = overlayAction,
            toolType = effectiveToolType,
            x = x,
            y = y,
            pressure = pressure,
            tiltX = tiltX,
            tiltY = tiltY,
            invalidateNow = invalidateNow
        )

        NativeEngine.sendPointerEvent(
            pointerId = pointerId,
            action = nativeAction,
            toolType = effectiveToolType,
            normX = toNormX(x, width),
            normY = toNormY(y, height),
            pressure = pressure,
            tiltX = tiltX,
            tiltY = tiltY,
            buttons = effectiveButtons,
            timestampUs = timestampUs
        )
    }

    override fun onGenericMotion(v: View, event: MotionEvent): Boolean {
        v.requestUnbufferedDispatch(event)
        // Handles stylus hover movement (in-air stylus tracking)
        val actionMasked = event.actionMasked
        if (actionMasked == MotionEvent.ACTION_HOVER_MOVE
            || actionMasked == MotionEvent.ACTION_HOVER_ENTER
            || actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            val width = v.width.toFloat()
            val height = v.height.toFloat()
            if (width <= 0f || height <= 0f || event.pointerCount == 0) return false

            val toolType = event.getToolType(0)
            if (penOnlyMode && toolType == MotionEvent.TOOL_TYPE_FINGER) {
                return false
            }

            val pointerId = event.getPointerId(0)
            val buttonState = event.buttonState

            if (actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
                for (h in 0 until event.historySize) {
                    forwardPointerSample(
                        pointerId = pointerId,
                        overlayAction = MotionEvent.ACTION_HOVER_MOVE,
                        nativeAction = 4, // actions::HOVER_MOVE
                        toolType = toolType,
                        buttonState = buttonState,
                        x = event.getHistoricalX(0, h),
                        y = event.getHistoricalY(0, h),
                        rawPressure = 0f,
                        tiltRad = event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, 0, h),
                        orientRad = event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, 0, h),
                        width = width,
                        height = height,
                        timestampUs = event.getHistoricalEventTime(h) * 1000L,
                        invalidateNow = false
                    )
                }
            }

            val action = when (actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> 3
                MotionEvent.ACTION_HOVER_MOVE -> 4
                MotionEvent.ACTION_HOVER_EXIT -> 5
                else -> 4
            }

            forwardPointerSample(
                pointerId = pointerId,
                overlayAction = actionMasked,
                nativeAction = action,
                toolType = toolType,
                buttonState = buttonState,
                x = event.x,
                y = event.y,
                rawPressure = 0f,
                tiltRad = event.getAxisValue(MotionEvent.AXIS_TILT, 0),
                orientRad = event.getAxisValue(MotionEvent.AXIS_ORIENTATION, 0),
                width = width,
                height = height,
                timestampUs = event.eventTime * 1000L,
                invalidateNow = true
            )
            return true
        }
        return false
    }

    companion object {
        /** The stream never runs faster than this, whatever the panel can do. */
        const val MAX_STREAM_FPS = 144f
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"
        const val EXTRA_PIN = "pin"
        const val EXTRA_USB_TETHER = "usb_tether"
        const val EXTRA_HOST_ID = "host_id"

        private const val TETHER_REDISCOVERY_DELAY_MS = 1500L

        private const val BACK_CONFIRM_MS = 2000L
        private const val MAX_ZOOM = 5f
        private const val TAP_MAX_MS = 250L
        private const val DOUBLE_TAP_MS = 400L
        private const val TAP_SLOP_DP = 24f
    }
}
