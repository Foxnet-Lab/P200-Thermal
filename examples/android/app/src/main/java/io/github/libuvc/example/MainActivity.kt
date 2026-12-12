package io.github.libuvc.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.util.Log
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** P200 UVC preview with a collapsible UI, read-only XU probe and Wi-Fi AP test. */
class MainActivity : Activity(), TextureView.SurfaceTextureListener, AdapterView.OnItemSelectedListener {
    private lateinit var usbManager: UsbManager
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var preview: AspectRatioTextureView
    private lateinit var modeSpinner: Spinner
    private lateinit var aspectSpinner: Spinner
    private lateinit var statusView: TextView
    private lateinit var usbStatusView: TextView
    private lateinit var xuStatusView: TextView
    private lateinit var wifiStatusView: TextView
    private lateinit var wifiButton: Button
    private lateinit var browseButton: Button
    private lateinit var topPanel: View
    private lateinit var uiToggle: Button
    private lateinit var gestureDetector: GestureDetector
    private var uiVisible = true
    private lateinit var flipHButton: android.widget.ToggleButton
    private lateinit var flipVButton: android.widget.ToggleButton

    // All operations which can block on USB transfers run serially here.
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var started = false
    private var device: UsbDevice? = null
    private var camera: UvcCamera? = null
    private var surface: Surface? = null
    private var streaming: String? = null
    private var lastFrames = 0
    private var lastTime = 0L
    private var stallCount = 0
    private var softRestarts = 0
    private var restarting = false
    private var frameWidth = 0
    private var frameHeight = 0
    private var modeIndices: List<Int> = emptyList()
    private var selectedModeLabel: String? = null
    private var rotation = 0
    private var wifiFlipH = false
    private var wifiFlipV = false
    private var selectedAspect = "Source"
    private var pendingWifiSsid = ""
    private var pendingWifiPassword = ""
    private var requestedNetwork: Network? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var wifiAutotest = false

    private val aspectOptions = listOf(
        "Source", "Center", "Stretch", "Fill", "16:9", "9:16", "16:10", "10:16", "4:3", "3:4", "3:2", "2:3",
        "5:4", "4:5", "1:1", "2:1", "1:2", "21:9", "9:21", "17:9", "9:17",
        "20:9", "9:20", "19.5:9", "9:19.5", "1.85:1", "1:1.85", "2.39:1", "1:2.39",
    )

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val dev = intent.usbDevice ?: return
            when (intent.action) {
                ACTION_USB_PERMISSION -> if (dev == device) {
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        openCamera(dev)
                    } else {
                        device = null
                        setStatus(getString(R.string.usb_permission_denied))
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> findCamera()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (dev == device) {
                    closeCamera()
                    findCamera()
                }
            }
        }
    }

    private val statsUpdater = object : Runnable {
        override fun run() {
            if (started) checkStreamHealth()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureEdgeToEdge()
        setContentView(R.layout.activity_main)
        applySystemBarInsets()
        usbManager = getSystemService(UsbManager::class.java)
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        preview = findViewById(R.id.preview)
        modeSpinner = findViewById(R.id.mode)
        aspectSpinner = findViewById(R.id.aspect)
        statusView = findViewById(R.id.status)
        usbStatusView = findViewById(R.id.usb_status)
        xuStatusView = findViewById(R.id.xu_status)
        wifiStatusView = findViewById(R.id.wifi_status)
        wifiButton = findViewById(R.id.wifi_connect)
        browseButton = findViewById(R.id.wifi_browse)
        topPanel = findViewById(R.id.top_panel)
        uiToggle = findViewById(R.id.ui_toggle)
        flipHButton = findViewById(R.id.flip_h)
        flipVButton = findViewById(R.id.flip_v)

        preview.surfaceTextureListener = this
        modeSpinner.onItemSelectedListener = this
        aspectSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            aspectOptions,
        )
        selectedAspect = "Source"
        aspectSpinner.setSelection(aspectOptions.indexOf(selectedAspect))
        aspectSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                selectedAspect = aspectOptions[position]
                updatePreviewTransform()
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }

        findViewById<Button>(R.id.rotate_left).setOnClickListener { setRotation(rotation - 90) }
        findViewById<Button>(R.id.rotate_right).setOnClickListener { setRotation(rotation + 90) }
        findViewById<Button>(R.id.rotate_180).setOnClickListener { setRotation(rotation + 180) }
        findViewById<Button>(R.id.rotate_reset).setOnClickListener { setRotation(0) }
        flipHButton.setOnCheckedChangeListener { _, checked ->
            wifiFlipH = checked
            updatePreviewTransform()
        }
        flipVButton.setOnCheckedChangeListener { _, checked ->
            wifiFlipV = checked
            updatePreviewTransform()
        }
        findViewById<Button>(R.id.probe_xu).setOnClickListener { probeExtensionUnit() }
        uiToggle.setOnClickListener { toggleCameraUi() }
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                toggleCameraUi()
                return true
            }
        })
        preview.setOnTouchListener { _, event -> gestureDetector.onTouchEvent(event) }
        wifiButton.setOnClickListener {
            if (wifiCallback == null) showWifiDialog() else disconnectCameraWifi()
        }
        browseButton.setOnClickListener {
            startActivity(Intent(this, MediaBrowserActivity::class.java).apply {
                putExtra("host", WIFI_CAMERA_IP)
            })
        }
        registerUsbReceiver()

        /* Remote-test hook: `am start --ez wifi_autotest true` runs the
         * hotspot join+probe unattended a few seconds after launch. Used
         * while Tailscale (the ADB transport) is paused from the host —
         * netd pins this uid to the VPN network, which otherwise makes
         * bindProcessToNetwork refuse the camera network. */
        if (intent.getBooleanExtra("wifi_autotest", false)) {
            wifiAutotest = true
            Log.i(TAG, "Wi-Fi autotest scheduled")
            Handler(Looper.getMainLooper()).postDelayed({
                pendingWifiSsid = WIFI_DEFAULT_SSID
                pendingWifiPassword = WIFI_DEFAULT_PASSWORD
                requestCameraWifi()
            }, 3000)
        }
    }

    private fun configureEdgeToEdge() {
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        /* insetsController is not yet attached during onCreate on some
         * Android 14 devices — defer any appearance change until the window
         * has a DecorView that can answer for it. */
        window.decorView.post {
            window.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        }
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun applySystemBarInsets() {
        val root = findViewById<View>(R.id.root)
        val top = findViewById<View>(R.id.top_panel)
        val toggle = findViewById<View>(R.id.ui_toggle)
        val topLeft = top.paddingLeft
        val topTop = top.paddingTop
        val topRight = top.paddingRight
        val topBottom = top.paddingBottom
        val toggleParams = toggle.layoutParams as android.widget.FrameLayout.LayoutParams
        val toggleTop = toggleParams.topMargin
        val toggleEnd = toggleParams.rightMargin
        root.setOnApplyWindowInsetsListener { _, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            top.setPadding(topLeft + safe.left, topTop + safe.top, topRight + safe.right, topBottom)
            /* The floating Hide/Show control is the only always-visible
             * chrome, so it must clear the status bar and any cutout too. */
            toggleParams.topMargin = toggleTop + safe.top
            toggleParams.rightMargin = toggleEnd + safe.right
            toggle.setLayoutParams(toggleParams)
            insets
        }
        root.requestApplyInsets()
    }

    /** Hide the control panel and system bars so the preview owns the full screen. */
    private fun toggleCameraUi() {
        uiVisible = !uiVisible
        topPanel.visibility = if (uiVisible) View.VISIBLE else View.GONE
        uiToggle.text = if (uiVisible) "Hide UI" else "Show UI"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                if (uiVisible) controller.show(WindowInsets.Type.systemBars())
                else controller.hide(WindowInsets.Type.systemBars())
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            findCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
        handler.post(statsUpdater)
    }

    override fun onStop() {
        started = false
        handler.removeCallbacks(statsUpdater)
        closeCamera()
        super.onStop()
    }

    override fun onDestroy() {
        disconnectCameraWifi()
        unregisterReceiver(usbReceiver)
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        findCamera()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_CAMERA -> if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                findCamera()
            } else {
                setStatus(getString(R.string.camera_permission_denied))
            }
            REQUEST_NEARBY_WIFI -> if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                connectToCameraWifi(pendingWifiSsid, pendingWifiPassword)
            } else {
                wifiStatusView.text = "Nearby Wi-Fi permission denied"
            }
        }
    }

    private fun findCamera() {
        if (!started || device != null) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return

        val devices = usbManager.deviceList.values.filter { it.isVideo() && it.isP200() }
        val dev = intent.usbDevice?.takeIf {
            it.isVideo() && it.isP200() && devices.any { found -> found.deviceName == it.deviceName }
        } ?: devices.firstOrNull()
        if (dev == null) {
            usbStatusView.text = "P200 not seen on USB host"
            setStatus(getString(R.string.no_camera))
            return
        }

        device = dev
        usbStatusView.text = String.format(
            "USB %04x:%04x · %s · v%s",
            dev.vendorId,
            dev.productId,
            dev.productName ?: dev.deviceName,
            dev.version,
        )
        if (usbManager.hasPermission(dev)) {
            openCamera(dev)
            return
        }
        setStatus(getString(R.string.waiting_for_permission, dev.productName ?: dev.deviceName))
        val result = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        usbManager.requestPermission(dev, PendingIntent.getBroadcast(this, 0, result, flags))
    }

    private fun openCamera(dev: UsbDevice) {
        setStatus("Opening ${dev.productName ?: "USB camera"}…")
        cameraExecutor.execute {
            val result = runCatching { UvcCamera.open(usbManager, dev) }
            handler.post {
                result.fold(
                    onSuccess = { cam -> onCameraOpened(dev, cam) },
                    onFailure = { error ->
                        if (dev == device) {
                            device = null
                            setStatus("USB open failed: ${error.message}")
                        }
                    },
                )
            }
        }
    }

    private fun onCameraOpened(dev: UsbDevice, cam: UvcCamera) {
        if (dev != device) {
            cameraExecutor.execute { cam.close() }
            return
        }
        camera = cam
        surface?.let(cam::setSurface)
        if (cam.modes.isEmpty()) {
            setStatus("Camera attached, but no supported MJPEG/YUYV mode was found")
            return
        }
        modeIndices = cam.modes.indices.sortedBy { displayModeScore(cam.modes[it]) }
        val displayedModes = modeIndices.map { cam.modes[it] }
        modeSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            displayedModes,
        )
        val savedPosition = selectedModeLabel?.let { label ->
            modeIndices.indexOfFirst { cam.modes[it] == label }
        } ?: -1
        val preferredPosition = modeIndices.indexOfFirst { cam.modes[it].contains("MJPG 1280x720", true) }
        val defaultPosition = modeIndices.indexOf(cam.defaultMode).takeIf { it >= 0 } ?: 0
        modeSpinner.setSelection(
            when {
                savedPosition >= 0 -> savedPosition
                preferredPosition >= 0 -> preferredPosition
                else -> defaultPosition
            }
        )
        modeSpinner.visibility = View.VISIBLE
        setStatus("P200 ready · MJPEG preferred · no firmware/vendor writes")
    }

    private fun closeCamera() {
        val cam = camera
        camera = null
        device = null
        streaming = null
        modeSpinner.visibility = View.GONE
        if (cam != null) {
            cam.setSurface(null)
            cameraExecutor.execute { cam.close() }
        }
    }

    override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
        val cam = camera ?: return
        val modeIndex = modeIndices.getOrNull(position) ?: return
        val mode = cam.modes[modeIndex]
        if (mode == streaming || restarting) return
        streaming = null
        setStatus("Starting $mode…")
        cameraExecutor.execute {
            val result = runCatching { cam.start(modeIndex) }
            handler.post {
                if (cam !== camera) return@post
                result.fold(
                    onSuccess = { size ->
                        frameWidth = size.width
                        frameHeight = size.height
                        preview.setFrameSize(size.width, size.height)
                        updatePreviewTransform()
                        streaming = mode
                        selectedModeLabel = mode
                        lastTime = 0L
                    },
                    onFailure = { setStatus("Cannot start $mode: ${it.message}") },
                )
            }
        }
    }

    override fun onNothingSelected(parent: AdapterView<*>) = Unit

    private fun setRotation(value: Int) {
        rotation = ((value % 360) + 360) % 360
        updatePreviewTransform()
    }

    private fun updatePreviewTransform() {
        val fullScreen = selectedAspect == "Source" || selectedAspect == "Center" ||
            selectedAspect == "Stretch" || selectedAspect == "Fill"
        val ratio = if (fullScreen) null else aspectRatio(selectedAspect)
        preview.setViewTransform(rotation, wifiFlipH, wifiFlipV, ratio, selectedAspect)
    }

    private fun probeExtensionUnit() {
        val cam = camera
        if (cam == null) {
            xuStatusView.text = "Connect the P200 before probing its extension unit"
            return
        }
        xuStatusView.text = "Reading UVC XU 10/1…"
        cameraExecutor.execute {
            val result = runCatching { cam.probeP200Extension() }
            handler.post {
                xuStatusView.text = result.getOrElse { "Read-only XU query failed: ${it.message}" }
            }
        }
    }

    private fun showWifiDialog() {
        val ssid = EditText(this).apply {
            hint = "P200 hotspot SSID"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            setText(WIFI_DEFAULT_SSID)
        }
        val password = EditText(this).apply {
            hint = "Password (leave blank for open AP)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setText(WIFI_DEFAULT_PASSWORD)
        }
        val note = TextView(this).apply {
            text = "Android will show a system join prompt. This is a local-only connection test; it may interrupt wireless ADB if the phone has no alternate route."
            setTextColor(0xff45515c.toInt())
            textSize = 12f
            setPadding(0, 0, 0, 12)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 0)
            addView(note)
            addView(ssid)
            addView(password)
        }
        AlertDialog.Builder(this)
            .setTitle("Join P200 Wi-Fi hotspot")
            .setView(content)
            .setPositiveButton("Connect") { _, _ ->
                pendingWifiSsid = ssid.text.toString().trim()
                pendingWifiPassword = password.text.toString()
                requestCameraWifi()
            }
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Disconnect") { _, _ -> disconnectCameraWifi() }
            .show()
    }

    private fun requestCameraWifi() {
        if (pendingWifiSsid.isBlank()) {
            wifiStatusView.text = "Enter the camera hotspot SSID"
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQUEST_NEARBY_WIFI)
            return
        }
        connectToCameraWifi(pendingWifiSsid, pendingWifiPassword)
    }

    private fun connectToCameraWifi(ssid: String, passphrase: String) {
        disconnectCameraWifi()
        val specifier = try {
            WifiNetworkSpecifier.Builder().setSsid(ssid).apply {
                if (passphrase.isNotEmpty()) setWpa2Passphrase(passphrase)
            }.build()
        } catch (error: IllegalArgumentException) {
            pendingWifiPassword = ""
            wifiStatusView.text = "Wi-Fi settings rejected: ${error.message}"
            return
        }
        pendingWifiPassword = ""
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                requestedNetwork = network
                val properties = connectivityManager.getLinkProperties(network)
                val addresses = properties?.linkAddresses?.joinToString { it.address.hostAddress ?: "?" }
                    .orEmpty()
                val gateway = properties?.routes?.firstOrNull { it.isDefaultRoute }?.gateway?.hostAddress
                runOnUiThread {
                    wifiStatusView.text = buildString {
                        append("Camera Wi-Fi connected")
                        if (addresses.isNotBlank()) append(" · IP $addresses")
                        if (gateway != null) append(" · GW $gateway")
                    }
                    wifiButton.text = "Disconnect Wi-Fi"
                    browseButton.visibility = View.VISIBLE
                }
                /* Keep the process bound to the camera's local-only network
                 * for the whole session: every HttpURLConnection in the media
                 * browser then goes out wlan1. Earlier tests showed binding
                 * from a background/callback thread is refused, so do it on
                 * the main thread and keep it until Disconnect/onLost. */
                runOnUiThread { connectivityManager.bindProcessToNetwork(network) }
                probeCameraWifi(network)
            }

            override fun onUnavailable() {
                runOnUiThread {
                    wifiStatusView.text = "Wi-Fi request unavailable or cancelled"
                    wifiButton.text = "Camera Wi-Fi"
                    browseButton.visibility = View.GONE
                    wifiCallback = null
                    requestedNetwork = null
                }
            }

            override fun onLost(network: Network) {
                if (requestedNetwork == network) requestedNetwork = null
                if (wifiCallback === this) wifiCallback = null
                runOnUiThread {
                    wifiStatusView.text = "Camera Wi-Fi disconnected"
                    wifiButton.text = "Camera Wi-Fi"
                    browseButton.visibility = View.GONE
                }
            }
        }
        wifiCallback = callback
        wifiStatusView.text = "Requesting Android's local-only Wi-Fi connection…"
        try {
            connectivityManager.requestNetwork(request, callback, 45_000)
            wifiButton.text = "Cancel Wi-Fi"
        } catch (error: SecurityException) {
            wifiCallback = null
            wifiStatusView.text = "Wi-Fi permission denied: ${error.message}"
        } catch (error: RuntimeException) {
            wifiCallback = null
            wifiStatusView.text = "Wi-Fi request failed: ${error.message}"
        }
    }

    /** Reachability probe over the requested local-only network: the camera
     * serves a lighttpd listing on port 80 and a proprietary service on
     * port 6000 (verified from a Linux client joined to the same AP).
     * The documented pattern for specifier networks is to bind the process
     * to the network for the probe's duration: per-socket network.socketFactory
     * binding failed with EPERM on the Pixel, and HttpURLConnection is
     * blocked by cleartext policy, so port 80 is probed with a raw socket
     * speaking minimal HTTP. */
    private fun probeCameraWifi(network: Network) {
        Thread {
            var httpState = "camera HTTP ?"
            var portState = ":6000 ?"
            val props = connectivityManager.getLinkProperties(network)
            val localIpv4 = props?.linkAddresses?.map { it.address }
                ?.firstOrNull { it is java.net.Inet4Address }?.hostAddress
            Log.i(TAG, "Wi-Fi probe net=${network.networkHandle} addrs=${props?.linkAddresses} routes=${props?.routes}")
            /* Connect strategies, in order: plain socket (works if the
             * process bind below took effect), per-socket network.bindSocket,
             * then binding to the wlan1 source address learned from DHCP so
             * the kernel's on-link route carries the packet out the camera
             * interface even if framework binding refuses. */
            fun connectP(port: Int, timeoutMs: Int): java.net.Socket {
                val addr = InetSocketAddress(WIFI_CAMERA_IP, port)
                try {
                    val s = java.net.Socket()
                    s.connect(addr, timeoutMs)
                    Log.i(TAG, "Wi-Fi probe :$port via plain local=${s.localAddress}")
                    return s
                } catch (e: Exception) {
                    Log.i(TAG, "Wi-Fi probe :$port plain failed: ${e.message}")
                }
                try {
                    val s = java.net.Socket()
                    network.bindSocket(s)
                    s.connect(addr, timeoutMs)
                    Log.i(TAG, "Wi-Fi probe :$port via bindSocket local=${s.localAddress}")
                    return s
                } catch (e: Exception) {
                    Log.i(TAG, "Wi-Fi probe :$port bindSocket failed: ${e.message}")
                }
                val s = java.net.Socket()
                s.bind(InetSocketAddress(localIpv4, 0))
                s.connect(addr, timeoutMs)
                Log.i(TAG, "Wi-Fi probe :$port via sourcebind local=${s.localAddress}")
                return s
            }
            val caps = connectivityManager.getNetworkCapabilities(network)
            val activeCaps = connectivityManager.getNetworkCapabilities(
                connectivityManager.activeNetwork)
            val vpnActive = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            Log.i(TAG, "Wi-Fi probe caps=$caps vpnActive=$vpnActive localIpv4=$localIpv4")
            try {
                Log.i(TAG, "Wi-Fi probe start (process bound in onAvailable)")
                try {
                    val sock = connectP(80, 4000)
                    sock.soTimeout = 4000
                    val out = sock.getOutputStream()
                    out.write("GET / HTTP/1.0\r\nHost: $WIFI_CAMERA_IP\r\n\r\n".toByteArray())
                    out.flush()
                    val buf = ByteArray(8192)
                    val n = sock.getInputStream().read(buf)
                    val body = if (n > 0) String(buf, 0, n) else ""
                    sock.close()
                    httpState = when {
                        "lighttpd" in body -> "camera HTTP OK"
                        body.startsWith("HTTP/") -> "HTTP unexpected body"
                        else -> "HTTP empty reply"
                    }
                    Log.i(TAG, "Wi-Fi probe HTTP $httpState ($n bytes)")
                } catch (e: Exception) {
                    httpState = "camera HTTP failed"
                    Log.i(TAG, "Wi-Fi probe HTTP failed: ${e.message}")
                }
                try {
                    val sock = connectP(6000, 2500)
                    sock.close()
                    portState = ":6000 open"
                    Log.i(TAG, "Wi-Fi probe :6000 open")
                } catch (e: Exception) {
                    portState = ":6000 ${e.javaClass.simpleName}"
                    Log.i(TAG, "Wi-Fi probe :6000 failed: ${e.message}")
                }
            } catch (e: Exception) {
                Log.i(TAG, "Wi-Fi probe failed: ${e.message}")
                httpState = "camera HTTP failed"
                portState = ":6000 ?"
            }
            val vpnHint = if (vpnActive && httpState.contains("failed"))
                " · (VPN may block the camera network — pause it to browse files)" else ""
            val summary = "Camera Wi-Fi connected · $httpState · $portState$vpnHint"
            runOnUiThread {
                if (requestedNetwork === network) wifiStatusView.text = summary
            }
            /* Remote-test safety only: in autotest mode, disconnecting drops
             * the phone back to its normal network on its own. Interactive
             * users stay on the camera network until they tap Disconnect. */
            if (wifiAutotest) {
                Handler(Looper.getMainLooper()).postDelayed({
                    if (requestedNetwork === network) {
                        Log.i(TAG, "Wi-Fi probe auto-disconnect")
                        disconnectCameraWifi()
                    }
                }, 25_000)
            }
        }.start()
    }

    private fun disconnectCameraWifi() {
        runCatching { connectivityManager.bindProcessToNetwork(null) }
        val callback = wifiCallback
        wifiCallback = null
        requestedNetwork = null
        if (callback != null) {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
        if (::wifiStatusView.isInitialized) wifiStatusView.text = "Wi-Fi test: disconnected"
        if (::wifiButton.isInitialized) wifiButton.text = "Camera Wi-Fi"
        if (::browseButton.isInitialized) browseButton.visibility = View.GONE
    }

    private fun updateStats() {
        val cam = camera ?: return
        val mode = streaming ?: return
        val frames = cam.frameCount()
        val now = SystemClock.elapsedRealtime()
        if (lastTime != 0L) {
            val fps = (frames - lastFrames) * 1000f / (now - lastTime)
            statusView.text = "$mode · ${"%.1f".format(fps)} fps"
        }
        lastFrames = frames
        lastTime = now
    }

    /**
     * Runs every second while started. Recovers from the two ways a UVC
     * stream silently dies in the field: the camera vanishing from the bus
     * (app stopped, receiver missed, stale handle), and the camera sitting on
     * the bus but pumping zero frames (firmware hang after a mid-stream
     * power cut). Both are fixed the same way: close everything and reopen.
     */
    private fun checkStreamHealth() {
        val held = device
        val onBus = held != null && usbManager.deviceList.values.any {
            it.isVideo() && it.isP200() && it.deviceName == held.deviceName
        }

        if (camera == null) {
            if (held == null || !onBus) {
                if (held != null) closeCamera()
                findCamera()
            }
            return
        }
        if (!onBus) {
            closeCamera()
            findCamera()
            return
        }
        if (restarting || streaming == null) return

        val frames = camera!!.frameCount()
        val now = SystemClock.elapsedRealtime()
        if (lastTime != 0L) {
            val fps = (frames - lastFrames) * 1000f / (now - lastTime)
            statusView.text = "$streaming · ${"%.1f".format(fps)} fps"
            if (frames == lastFrames) {
                stallCount++
                /* A soft stream restart clears a wedged probe/commit, but a
                 * phone that has cut VBUS or wedged the isochronous endpoint
                 * only recovers from a bus-level device reset — the same
                 * reset a physical replug performs. Escalate once two soft
                 * restarts have failed to bring frames back. */
                if (softRestarts >= 2 || stallCount >= 8) {
                    stallCount = 0
                    softRestarts = 0
                    setStatus("Stream stalled — USB device reset")
                    closeCamera()
                    resetAndRefind()
                    return
                }
                if (stallCount >= 5) {
                    stallCount = 0
                    /* Restart the stream on the same USB handle. camera_start()
                     * re-runs the probe with the kernel-style SET_INTERFACE(alt=0)
                     * reset, which clears a wedged streaming endpoint without
                     * the churn of closing and reopening the whole device. */
                    val liveCam = camera ?: return
                    val label = streaming ?: return
                    val idx = liveCam.modes.indexOfFirst { it == label }
                    if (idx < 0) return
                    restarting = true
                    softRestarts++
                    setStatus("Stream stalled — restarting $label")
                    cameraExecutor.execute {
                        try {
                            liveCam.start(idx)
                            handler.post {
                                if (camera === liveCam) {
                                    streaming = label
                                    lastTime = 0L
                                    restarting = false
                                }
                            }
                        } catch (_: Exception) {
                            handler.post { restarting = false }
                        }
                    }
                }
            } else {
                stallCount = 0
                softRestarts = 0
            }
        }
        lastFrames = frames
        lastTime = now
    }

    /** Issue a bus-level device reset before reopening the camera. The reset
     * must happen while a UsbDeviceConnection to the device is open, so do it
     * inside a throwaway open that UvcCamera.open() provides. */
    private fun resetAndRefind() {
        val dev = device
        cameraExecutor.execute {
            if (dev != null) {
                runCatching {
                    UvcCamera.open(usbManager, dev).use { it.usbReset() }
                }.onFailure { setStatus("USB reset failed: ${it.message}") }
            }
            handler.post { findCamera() }
        }
    }

    private fun setStatus(text: String) {
        statusView.text = text
    }

    override fun onSurfaceTextureAvailable(texture: android.graphics.SurfaceTexture, width: Int, height: Int) {
        surface?.release()
        surface = Surface(texture)
        camera?.setSurface(surface)
    }

    override fun onSurfaceTextureSizeChanged(texture: android.graphics.SurfaceTexture, width: Int, height: Int) {
        updatePreviewTransform()
    }

    override fun onSurfaceTextureDestroyed(texture: android.graphics.SurfaceTexture): Boolean {
        camera?.setSurface(null)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: android.graphics.SurfaceTexture) = Unit

    private fun aspectRatio(label: String): Float? = when (label) {
        "16:9" -> 16f / 9f
        "9:16" -> 9f / 16f
        "16:10" -> 1.6f
        "10:16" -> 10f / 16f
        "4:3" -> 4f / 3f
        "3:4" -> 3f / 4f
        "3:2" -> 1.5f
        "2:3" -> 2f / 3f
        "5:4" -> 1.25f
        "4:5" -> 0.8f
        "1:1" -> 1f
        "2:1" -> 2f
        "1:2" -> 0.5f
        "21:9" -> 21f / 9f
        "9:21" -> 9f / 21f
        "17:9" -> 17f / 9f
        "9:17" -> 9f / 17f
        "20:9" -> 20f / 9f
        "9:20" -> 9f / 20f
        "19.5:9" -> 19.5f / 9f
        "9:19.5" -> 9f / 19.5f
        "1.85:1" -> 1.85f
        "1:1.85" -> 1f / 1.85f
        "2.39:1" -> 2.39f
        "1:2.39" -> 1f / 2.39f
        else -> null
    }

    private fun displayModeScore(label: String): Int = when {
        label.contains("MJPG 1280x720", ignoreCase = true) -> 0
        label.contains("MJPG", ignoreCase = true) -> 1
        label.contains("YUYV 640x480", ignoreCase = true) -> 2
        else -> 10
    }

    private fun UsbDevice.isP200() = vendorId == P200_VENDOR_ID && productId == P200_PRODUCT_ID

    private fun UsbDevice.isVideo() =
        (0 until interfaceCount).any { getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }

    private val Intent.usbDevice: UsbDevice?
        get() = if (Build.VERSION.SDK_INT >= 34) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    private val UsbDevice.displayName: String
        get() = productName ?: deviceName

    companion object {
        private const val ACTION_USB_PERMISSION = "live.foxnet.thermal.USB_PERMISSION"
        private const val REQUEST_CAMERA = 1
        private const val REQUEST_NEARBY_WIFI = 2
        private const val P200_VENDOR_ID = 0x12d1
        private const val P200_PRODUCT_ID = 0x4341
        private const val TAG = "p200-thermal"
        /* P200 Wi-Fi AP defaults, verified against a real camera hotspot;
         * both fields stay editable in the dialog. */
        private const val WIFI_DEFAULT_SSID = "ThermalCamera"
        private const val WIFI_DEFAULT_PASSWORD = "123456789"
        private const val WIFI_CAMERA_IP = "192.168.1.1"
    }
}
