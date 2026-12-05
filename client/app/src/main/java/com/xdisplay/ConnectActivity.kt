package com.xdisplay

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Connection picker: USB Tethering (works on every Android device with zero USB debugging),
 * Wi-Fi auto-discovery, direct USB (ADB/AOA), or manual IP address.
 */
class ConnectActivity : Activity() {
    private lateinit var store: ConnectionStore
    private lateinit var messageView: TextView
    private lateinit var usbTetherHolder: LinearLayout
    private lateinit var hostList: LinearLayout
    private lateinit var lastButtonHolder: LinearLayout
    private lateinit var addressInput: EditText
    private lateinit var horizon: HorizonDrawable
    private lateinit var horizonStatus: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var multicastLock: WifiManager.MulticastLock? = null
    // null until the first render, so an empty list still draws the initial hint.
    private var shownRenderKey: String? = null
    private var lastIfaceSpec: String? = null
    private var pinDialog: AlertDialog? = null
    private var usbAttachedReceiver: BroadcastReceiver? = null
    /** Set when the user explicitly backed out of a session so auto-connect does not yank them back in. */
    private var suppressAutoConnect = false
    private var autoConnectTriggered = false

    private fun checkAndLaunchAoa(intentToCheck: Intent? = null): Boolean {
        val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        val accessory: UsbAccessory? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intentToCheck?.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            @Suppress("DEPRECATION")
            intentToCheck?.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        } ?: usbManager.accessoryList?.firstOrNull()

        if (accessory != null) {
            // Android grants the permission itself only when it launched us from its "Open
            // XDisplay?" prompt; opened any other way, ask once per accessory.
            if (!usbManager.hasPermission(accessory)) {
                if (permissionAskedFor != accessory) {
                    permissionAskedFor = accessory
                    usbManager.requestPermission(accessory, permissionIntent())
                }
                return false
            }
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
                    .putExtra(UsbManager.EXTRA_ACCESSORY, accessory)
            )
            finish()
            return true
        }
        return false
    }

    private var permissionAskedFor: UsbAccessory? = null

    private fun permissionIntent(): PendingIntent {
        // Mutable: the system adds EXTRA_ACCESSORY and EXTRA_PERMISSION_GRANTED to it.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName), flags)
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            val ifaces = NetworkUtils.activeInterfaces()
            val spec = NetworkUtils.toNativeSpec(ifaces)
            if (spec != lastIfaceSpec) {
                lastIfaceSpec = spec
                NativeEngine.setDiscoveryInterfaces(spec)
            }
            val tetherActive = NetworkUtils.isUsbTetheringActive(ifaces)
            renderDiscovered(NativeEngine.getDiscoveredHosts(), tetherActive)
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    private data class Host(
        val ip: String,
        val port: Int,
        val name: String,
        val hostId: String,
        val isUsbTether: Boolean
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ConnectionStore(this)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        @Suppress("DEPRECATION")
        window.statusBarColor = Ui.SKY_TOP
        @Suppress("DEPRECATION")
        window.navigationBarColor = Ui.BOARD
        NativeEngine.initNativeLogging()
        val content = buildLayout()
        setContentView(content)
        androidx.core.view.WindowCompat.getInsetsController(window, content).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        if (checkAndLaunchAoa(intent)) return
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (checkAndLaunchAoa(intent)) return
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        autoConnectTriggered = false
        if (checkAndLaunchAoa()) return
        // Some devices drop broadcast datagrams unless a multicast lock is held.
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        multicastLock = wifi?.createMulticastLock("xdisplay-discovery")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        val ifaces = NetworkUtils.activeInterfaces()
        val spec = NetworkUtils.toNativeSpec(ifaces)
        lastIfaceSpec = spec
        NativeEngine.setDiscoveryInterfaces(spec)
        NativeEngine.startDiscovery()
        val usbFilter = IntentFilter(ACTION_USB_PERMISSION)
        usbAttachedReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    checkAndLaunchAoa(intent)
                }
            }
        }
        // Only our own PendingIntent sends this action, so the receiver is not exported.
        ContextCompat.registerReceiver(this, usbAttachedReceiver, usbFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshLastTarget()
        shownRenderKey = null
        handler.post(refreshRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacksAndMessages(null)
        NativeEngine.stopDiscovery()
        multicastLock?.takeIf { it.isHeld }?.release()
        multicastLock = null
        pinDialog?.dismiss()
        usbAttachedReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) {}
            usbAttachedReceiver = null
        }
    }

    /** Shows why we are back here and, when the PC asked for a PIN, prompts for it. */
    private fun handleIntent(intent: Intent) {
        // Only MainActivity may tell us what to show or which host to ask a PIN for; this
        // activity is exported, so anything else could pop a PIN prompt for a fake PC.
        if (!InternalIntents.isInternal(intent)) return
        if (intent.getBooleanExtra(EXTRA_NO_AUTO_CONNECT, false)) {
            suppressAutoConnect = true
            intent.removeExtra(EXTRA_NO_AUTO_CONNECT)
        }
        val message = intent.getStringExtra(EXTRA_MESSAGE)
        if (message != null) {
            suppressAutoConnect = true
            showMessage(message, error = intent.getBooleanExtra(EXTRA_ERROR, false))
        }
        if (intent.getBooleanExtra(EXTRA_NEED_PIN, false)) {
            suppressAutoConnect = true
            val host = intent.getStringExtra(EXTRA_HOST) ?: return
            val target = Target(
                host,
                intent.getIntExtra(EXTRA_PORT, Target.DEFAULT_PORT),
                intent.getStringExtra(EXTRA_NAME) ?: host,
                intent.getBooleanExtra(EXTRA_USB_TETHER, false)
            )
            handler.post { askPin(target, intent.getStringExtra(EXTRA_HOST_ID)) }
        }
        intent.removeExtra(EXTRA_NEED_PIN)
        intent.removeExtra(EXTRA_MESSAGE)
    }

    // ---------------------------------------------------------------------------------------
    // Connecting
    // ---------------------------------------------------------------------------------------

    private fun connect(target: Target, hostId: String?) {
        suppressAutoConnect = false
        val unpaired = !target.isUsb && hostId != null && !store.hasCredentialFor(hostId)
        if (unpaired) askPin(target, hostId) else launch(target, hostId, pin = "")
    }

    private fun launch(target: Target, hostId: String?, pin: String) {
        store.lastTarget = target
        store.lastHostId = hostId
        startActivity(
            InternalIntents.mark(Intent(this, MainActivity::class.java))
                .putExtra(MainActivity.EXTRA_HOST, target.host)
                .putExtra(MainActivity.EXTRA_PORT, target.port)
                .putExtra(MainActivity.EXTRA_NAME, target.name)
                .putExtra(MainActivity.EXTRA_PIN, pin)
                .putExtra(MainActivity.EXTRA_USB_TETHER, target.isUsbTether)
                .putExtra(MainActivity.EXTRA_HOST_ID, hostId)
        )
    }

    private fun askPin(target: Target, hostId: String?) {
        if (isFinishing || isDestroyed) return
        pinDialog?.dismiss()
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(PIN_LENGTH))
            hint = "6-digit PIN"
            textSize = 32f
            letterSpacing = 0.14f
            gravity = Gravity.CENTER
            typeface = Ui.display(this@ConnectActivity)
            setTextColor(Ui.INK)
            setHintTextColor(Ui.INK_FADED)
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val pad = dp(24)
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(4), pad, 0)
            addView(
                label(
                    "Enter the PIN shown in XDisplay on the PC. You only need to do this once per tablet.",
                    16f, Ui.INK_FADED
                ).apply { setPadding(0, 0, 0, dp(10)) }
            )
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val title = TextView(this).apply {
            text = "Pair with ${target.name}"
            textSize = 24f
            typeface = Ui.display(this@ConnectActivity)
            setTextColor(Ui.INK)
            setPadding(pad, dp(24), pad, dp(8))
        }
        pinDialog = AlertDialog.Builder(this)
            .setCustomTitle(title)
            .setView(holder)
            .setPositiveButton("Pair") { _, _ -> launch(target, hostId, input.text.toString()) }
            .setNegativeButton("Cancel", null)
            .create()
            .also { dialog ->
                dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
                dialog.window?.setBackgroundDrawable(PaperDrawable(Ui.NEWSPRINT, seed = 77, tearPx = dp(5).toFloat()))
                dialog.show()
                for (which in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)) {
                    dialog.getButton(which)?.apply {
                        typeface = Ui.body(this@ConnectActivity, 600)
                        isAllCaps = false
                        textSize = 17f
                    }
                }
                val pair = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                pair.isEnabled = false
                input.addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) {
                        pair.isEnabled = (s?.length ?: 0) == PIN_LENGTH
                    }
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                })
                input.requestFocus()
                input.setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_DONE && input.text?.length == PIN_LENGTH) {
                        dialog.dismiss()
                        launch(target, hostId, input.text.toString())
                        true
                    } else {
                        false
                    }
                }
            }
    }

    private fun connectToTypedAddress() {
        val text = addressInput.text.toString().trim()
        val host = text.substringBefore(':')
        val port = if (text.contains(':')) text.substringAfter(':').toIntOrNull() else Target.DEFAULT_PORT
        val validHost = DeviceCapabilities.isValidIpv4Address(host)
        if (!validHost || port == null || port !in 1..65535) {
            showMessage("Enter the PC's IPv4 address, for example 192.168.1.20", error = true)
            return
        }
        showMessage("", error = false)
        connect(Target(host, port, host), hostId = null)
    }

    // ---------------------------------------------------------------------------------------
    // Rendering
    // ---------------------------------------------------------------------------------------

    private fun showMessage(text: String, error: Boolean) {
        messageView.text = text
        messageView.setTextColor(if (error) Ui.RUST else Ui.INK)
        messageView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    /** The horizon lights up once a PC answers; its caption says which. */
    private fun showFound(hosts: List<Host>) {
        horizon.setLit(hosts.isNotEmpty())
        horizonStatus.text = when (hosts.size) {
            0 -> "Looking for your PC"
            1 -> "Found ${hosts[0].name}"
            else -> "Found ${hosts.size} PCs"
        }
    }

    private fun refreshLastTarget() {
        lastButtonHolder.removeAllViews()
        val last = store.lastTarget ?: return
        val subtitle = when {
            last.isUsb -> "Direct USB"
            last.isUsbTether -> "USB tethering, ${last.host}"
            else -> "Wi-Fi, ${last.host}"
        }
        lastButtonHolder.addView(
            row("Reconnect to ${last.name}", subtitle) {
                connect(last, store.lastHostId)
            }
        )
    }

    private fun parseHosts(snapshot: String): List<Host> = snapshot.lineSequence().mapNotNull { line ->
        val parts = line.split('|')
        if (parts.size < 4) return@mapNotNull null
        val port = parts[1].toIntOrNull() ?: return@mapNotNull null
        val isUsbTether = parts.getOrNull(4) == "usb"
        Host(parts[0], port, parts[2], parts[3], isUsbTether)
    }.toList()

    @Suppress("SetTextI18n")
    private fun renderDiscovered(snapshot: String, tetherActive: Boolean) {
        val hosts = parseHosts(snapshot)
        val usbHosts = hosts.filter { it.isUsbTether }
        val wifiHosts = hosts.filter { !it.isUsbTether }

        // If a paired PC is discovered over USB Tethering, auto-connect immediately for zero-tap setup.
        if (!suppressAutoConnect && !autoConnectTriggered && pinDialog?.isShowing != true) {
            val pairedUsb = usbHosts.firstOrNull { store.hasCredentialFor(it.hostId) }
            if (pairedUsb != null) {
                autoConnectTriggered = true
                launch(Target(pairedUsb.ip, pairedUsb.port, pairedUsb.name, isUsbTether = true), pairedUsb.hostId, pin = "")
                return
            }
        }

        val renderKey = "$tetherActive|$snapshot"
        if (renderKey == shownRenderKey) return
        shownRenderKey = renderKey
        showFound(hosts)

        // 1. USB tethering: the recommended way in, so its first row carries the highlight.
        usbTetherHolder.removeAllViews()
        if (usbHosts.isNotEmpty()) {
            usbHosts.forEachIndexed { i, host ->
                val paired = store.hasCredentialFor(host.hostId)
                val detail = if (paired) {
                    "USB tethering, ${host.ip}. Paired, tap to connect."
                } else {
                    "USB tethering, ${host.ip}. Tap, then enter the PIN shown on the PC."
                }
                usbTetherHolder.addView(row(host.name, detail, highlighted = i == 0) {
                    connect(Target(host.ip, host.port, host.name, isUsbTether = true), host.hostId)
                })
            }
        } else if (tetherActive) {
            usbTetherHolder.addView(
                row(
                    "Looking for your PC",
                    "USB tethering is on. Start XDisplay on the PC. Tap here to open tethering settings."
                ) {
                    NetworkUtils.openUsbTetheringSettings(this)
                }
            )
        } else {
            usbTetherHolder.addView(
                row(
                    "Turn on USB tethering",
                    "Plug in the cable, tap here and switch USB tethering on. USB debugging isn't needed.",
                    highlighted = true
                ) {
                    NetworkUtils.openUsbTetheringSettings(this)
                }
            )
        }

        // 2. Wi-Fi discovered PCs
        hostList.removeAllViews()
        if (wifiHosts.isEmpty()) {
            hostList.addView(
                label(
                    "No PCs found on this network yet. Start XDisplay on the PC and keep both on the same Wi-Fi.",
                    16f, Ui.ON_BOARD_MUTED
                ).apply { setPadding(0, dp(2), 0, dp(6)) }
            )
        } else {
            for (host in wifiHosts) {
                val paired = store.hasCredentialFor(host.hostId)
                val detail = if (paired) "${host.ip}, paired" else "${host.ip}, needs the PIN once"
                hostList.addView(row(host.name, detail) {
                    connect(Target(host.ip, host.port, host.name, isUsbTether = false), host.hostId)
                })
            }
        }
    }

    private fun buildLayout(): View {
        val baseSide = dp(24)
        val baseBottom = dp(28)
        // One readable column: on a wide tablet the rows stay a comfortable length and centred.
        val maxColumn = dp(600)
        fun capped() = object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val avail = MeasureSpec.getSize(widthMeasureSpec)
                val cap = maxColumn + paddingLeft + paddingRight
                val spec = if (avail > cap) MeasureSpec.makeMeasureSpec(cap, MeasureSpec.EXACTLY) else widthMeasureSpec
                super.onMeasure(spec, heightMeasureSpec)
            }
        }.apply { orientation = LinearLayout.VERTICAL }

        // The horizon: full width, night until a PC answers. Name and caption sit in its sky.
        horizon = HorizonDrawable(tearPx = dp(7).toFloat())
        val band = android.widget.FrameLayout(this).apply { background = horizon }
        val bandText = capped().apply { setPadding(baseSide, dp(36), baseSide, dp(40)) }
        bandText.addView(label("XDisplay", 44f, Ui.ON_BOARD, display = true))
        bandText.addView(
            label("Use this tablet as a second screen and pen display for your Windows PC.", 17f, Ui.ON_BOARD)
                .apply { setPadding(0, dp(4), 0, 0); setShadowLayer(dp(6).toFloat(), 0f, 0f, Ui.SKY_TOP) }
        )
        horizonStatus = label("Looking for your PC", 17f, Ui.ON_BOARD, weight = 600).apply {
            setPadding(0, dp(26), 0, 0)
            setShadowLayer(dp(8).toFloat(), 0f, 0f, Ui.BOARD)
        }
        bandText.addView(horizonStatus)
        band.addView(
            bandText,
            android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
        )

        val root = capped().apply { setPadding(baseSide, dp(4), baseSide, baseBottom) }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(band, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        ViewCompat.setOnApplyWindowInsetsListener(page) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
                    or WindowInsetsCompat.Type.displayCutout()
                    or WindowInsetsCompat.Type.ime()
            )
            bandText.setPadding(baseSide + bars.left, dp(36) + bars.top, baseSide + bars.right, dp(40))
            root.setPadding(baseSide + bars.left, dp(4), baseSide + bars.right, baseBottom + bars.bottom)
            insets
        }

        messageView = label("", 16f, Ui.RUST).apply {
            visibility = View.GONE
            background = PaperDrawable(Ui.NEWSPRINT, seed = 5, tearPx = dp(4).toFloat())
            setPadding(dp(16), dp(12), dp(18), dp(14))
        }
        root.addView(messageView, spaced(top = 20))

        root.addView(section("Connect with a USB cable"))
        usbTetherHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(usbTetherHolder, spaced())

        lastButtonHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(lastButtonHolder, spaced())

        root.addView(section("PCs on this Wi-Fi"))
        hostList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(hostList, spaced())

        root.addView(section("Other ways to connect"))
        root.addView(
            row("Direct USB", "For tablets with USB debugging or accessory mode set up.") {
                connect(Target.USB, hostId = null)
            },
            spaced()
        )

        root.addView(label("Or type the PC's address", 16f, Ui.ON_BOARD_MUTED).apply { setPadding(0, dp(12), 0, dp(8)) })
        val addressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addressInput = EditText(this).apply {
            hint = "192.168.1.20"
            setHintTextColor(Ui.INK_FADED)
            setTextColor(Ui.INK)
            typeface = Ui.body(this@ConnectActivity, 500)
            textSize = 18f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
            background = scrap(Ui.NEWSPRINT, Ui.NEWSPRINT, seed = 31)
            setPadding(dp(16), dp(14), dp(16), dp(15))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) connectToTypedAddress()
                true
            }
        }
        addressRow.addView(addressInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addressRow.addView(
            Button(this).apply {
                text = getString(R.string.connect)
                isAllCaps = false
                stateListAnimator = null
                setTextColor(Ui.INK)
                typeface = Ui.display(this@ConnectActivity)
                textSize = 19f
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(24), dp(13), dp(26), dp(15))
                background = scrap(Ui.NEWSPRINT, Ui.OCHRE, seed = 32)
                setOnClickListener { connectToTypedAddress() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = dp(10) }
        )
        root.addView(addressRow, spaced())

        return ScrollView(this).apply {
            background = BoardDrawable()
            isFillViewport = true
            addView(page, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /**
     * A tappable scrap of newsprint. [highlighted] makes it ochre: use it for the one thing the
     * user should do next, never for more than one row on screen.
     */
    private fun row(title: String, detail: String, highlighted: Boolean = false, onClick: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Each title tears its own way, so a column of rows reads as separate scraps.
            val seed = title.hashCode()
            background = if (highlighted) {
                scrap(Ui.OCHRE, Ui.mix(Ui.OCHRE, Ui.INK, 0.14f), seed)
            } else {
                scrap(Ui.NEWSPRINT, Ui.NEWSPRINT_DEEP, seed)
            }
            setPadding(dp(20), dp(15), dp(22), dp(17))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(label(title, 20f, Ui.INK, display = true))
            addView(label(detail, 15f, if (highlighted) Ui.INK else Ui.INK_FADED).apply { setPadding(0, dp(4), 0, 0) })
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(10) }
        }

    private fun section(text: String): TextView =
        label(text, 21f, Ui.ON_BOARD, display = true).apply { setPadding(0, dp(30), 0, dp(12)) }

    private fun label(text: String, size: Float, color: Int, display: Boolean = false, weight: Int = 400): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = if (display) Ui.display(this@ConnectActivity) else Ui.body(this@ConnectActivity, weight)
            setLineSpacing(0f, if (display) 1.05f else 1.18f)
        }

    /**
     * A paper scrap that answers a press with [pressed], and keyboard focus with an ink edge so
     * focus is visible without a second accent colour.
     */
    private fun scrap(fill: Int, pressed: Int, seed: Int): android.graphics.drawable.Drawable {
        val tear = dp(4).toFloat()
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), PaperDrawable(pressed, seed, tear))
            addState(
                intArrayOf(android.R.attr.state_focused),
                android.graphics.drawable.LayerDrawable(
                    arrayOf(PaperDrawable(Ui.INK, seed + 1, tear, shadow = false), PaperDrawable(fill, seed, tear))
                ).apply { setLayerInset(1, dp(3), dp(3), dp(3), dp(3)) }
            )
            addState(intArrayOf(), PaperDrawable(fill, seed, tear))
        }
    }

    private fun spaced(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val ACTION_USB_PERMISSION = "com.xdisplay.USB_ACCESSORY_PERMISSION"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_ERROR = "error"
        const val EXTRA_NEED_PIN = "need_pin"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"
        const val EXTRA_HOST_ID = "host_id"
        const val EXTRA_USB_TETHER = "usb_tether"
        const val EXTRA_NO_AUTO_CONNECT = "no_auto_connect"

        private const val REFRESH_MS = 500L
        private const val PIN_LENGTH = 6
    }
}
