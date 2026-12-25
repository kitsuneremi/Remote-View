package com.remoteview.client

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewParent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import android.text.InputFilter
import android.view.inputmethod.InputMethodManager
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private enum class ControlMode {
        TOUCHPAD,
        JOYSTICK,
        DISABLED
    }

    private lateinit var hostListView: ListView
    private lateinit var statusView: TextView
    private lateinit var displayInfoView: TextView
    private lateinit var streamView: ImageView
    private lateinit var streamTextureView: TextureView
    private lateinit var streamInputView: View
    private lateinit var rootView: FrameLayout
    private lateinit var menuPanel: LinearLayout
    private lateinit var menuToggle: ImageButton
    private lateinit var menuOpacity: SeekBar
    private lateinit var menuOpacityValue: TextView
    private lateinit var hostUi: LinearLayout
    private lateinit var connectedUi: LinearLayout
    private lateinit var manualAddButton: ImageButton
    private lateinit var disconnectButton: Button
    private lateinit var statsToggle: Button
    private lateinit var audioToggle: Button
    private lateinit var statsView: TextView
    private lateinit var streamQuality: SeekBar
    private lateinit var streamQualityValue: TextView
    private lateinit var bandwidthLimit: SeekBar
    private lateinit var bandwidthLimitValue: TextView
    private lateinit var controlModeButton: Button
    private lateinit var keyboardButton: Button
    private lateinit var joystickView: JoystickView

    private val hosts = mutableListOf<HostInfo>()
    private val manualHosts = mutableSetOf<String>()
    private val hostLastSeen = mutableMapOf<String, Long>()
    private lateinit var hostAdapter: ArrayAdapter<HostInfo>
    private var discoveryReceiver: HostDiscoveryReceiver? = null
    private var streamReceiver: StreamReceiver? = null
    @Volatile
    private var connectedHost: HostInfo? = null

    private var displayWidth = 0
    private var displayHeight = 0
    private var refreshRate = 60
    private var densityDpi = 0
    private var streamQualitySetting = 65
    private var bandwidthLimitMbps = 15
    private var audioEnabled = true
    private var controlMode = ControlMode.TOUCHPAD
    @Volatile
    private var remoteInputSender: RemoteInputSender? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartLeft = 0
    private var dragStartTop = 0
    private var draggedMenuIcon = false
    private var touchSlop = 0
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var touchMoved = false
    private var rightButtonPressed = false
    private var joystickAxisX = 0f
    private var joystickAxisY = 0f
    private val longPressRunnable = Runnable {
        if (controlMode == ControlMode.TOUCHPAD &&
            !touchMoved &&
            connectedHost != null
        ) {
            rightButtonPressed = true
            remoteInputSender?.setButton("RIGHT", true)
        }
    }
    private val joystickMoveRunnable = object : Runnable {
        override fun run() {
            val sender = remoteInputSender ?: return
            if (controlMode != ControlMode.JOYSTICK ||
                (abs(joystickAxisX) < JOYSTICK_DEAD_ZONE &&
                    abs(joystickAxisY) < JOYSTICK_DEAD_ZONE)
            ) {
                return
            }
            sender.moveBy(
                (joystickAxisX * JOYSTICK_AXIS_SCALE).roundToInt(),
                (joystickAxisY * JOYSTICK_AXIS_SCALE).roundToInt()
            )
            mainHandler.postDelayed(this, JOYSTICK_REPEAT_INTERVAL_MS)
        }
    }

    private var statsVisible = false
    private var sessionStartedAt = 0L
    private var lastStatsUpdate = 0L
    private val framesReceived = AtomicInteger()
    private val bytesReceived = AtomicLong()
    private val latencyMilliseconds = AtomicLong(-1)
    private val packetLossSnapshot = AtomicReference<PacketLossSnapshot?>()
    private val audioPlaybackBufferStats = AtomicReference<AudioBufferStats?>()
    private var lastFramesReceived = 0
    private var lastBytesReceived = 0L
    private val frameLock = Any()
    private var pendingBitmap: Bitmap? = null
    private var pendingHost: HostInfo? = null
    private var frameScheduled = false
    private var displayedBitmap: Bitmap? = null
    @Volatile
    private var videoSurface: Surface? = null
    private var h264VideoActive = false

    private val drawLatestFrameRunnable = Runnable { drawLatestFrame() }

    private val streamSettingsRunnable = Runnable {
        val host = connectedHost ?: return@Runnable
        val quality = streamQualitySetting
        val bandwidth = bandwidthLimitMbps
        Thread {
            try {
                ConnectionRequester.configureStream(host, quality, bandwidth)
            } catch (ex: Exception) {
                showError(ex)
            }
        }.start()
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshHosts()
            mainHandler.postDelayed(this, HOST_REFRESH_INTERVAL_MS)
        }
    }

    private val statsRunnable = object : Runnable {
        override fun run() {
            updateSessionStats()
            mainHandler.postDelayed(this, STATS_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rootView = findViewById(R.id.root)
        hostListView = findViewById(R.id.host_list)
        statusView = findViewById(R.id.status)
        displayInfoView = findViewById(R.id.display_info)
        streamView = findViewById(R.id.stream_view)
        streamTextureView = findViewById(R.id.stream_texture)
        streamInputView = findViewById(R.id.stream_input)
        streamInputView.setOnTouchListener(::onStreamTouch)
        streamTextureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(
                surfaceTexture: SurfaceTexture,
                width: Int,
                height: Int
            ) {
                videoSurface?.release()
                videoSurface = Surface(surfaceTexture)
                applyPreferredFrameRate(videoSurface)
            }

            override fun onSurfaceTextureSizeChanged(
                surfaceTexture: SurfaceTexture,
                width: Int,
                height: Int
            ) = Unit

            override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
                videoSurface?.release()
                videoSurface = null
                return true
            }

            override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
        }
        menuPanel = findViewById(R.id.menu_panel)
        menuToggle = findViewById(R.id.menu_toggle)
        menuOpacity = findViewById(R.id.menu_opacity)
        menuOpacityValue = findViewById(R.id.menu_opacity_value)
        hostUi = findViewById(R.id.host_ui)
        connectedUi = findViewById(R.id.connected_ui)
        manualAddButton = findViewById(R.id.manual_add)
        disconnectButton = findViewById(R.id.disconnect_button)
        statsToggle = findViewById(R.id.stats_toggle)
        audioToggle = findViewById(R.id.audio_toggle)
        statsView = findViewById(R.id.stats_view)
        streamQuality = findViewById(R.id.stream_quality)
        streamQualityValue = findViewById(R.id.stream_quality_value)
        bandwidthLimit = findViewById(R.id.bandwidth_limit)
        bandwidthLimitValue = findViewById(R.id.bandwidth_limit_value)
        controlModeButton = findViewById(R.id.control_mode)
        keyboardButton = findViewById(R.id.keyboard_button)
        menuToggle.visibility = View.GONE
        statsView.visibility = View.GONE

        hostAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, hosts)
        hostListView.adapter = hostAdapter
        hostListView.setOnItemClickListener { _, _, position, _ ->
            connect(hosts[position])
        }

        manualAddButton.setOnClickListener { showManualHostDialog() }
        disconnectButton.setOnClickListener { disconnect() }
        statsToggle.setOnClickListener { toggleStats() }
        audioToggle.setOnClickListener { toggleAudio() }
        controlModeButton.setOnClickListener { toggleControlMode() }
        keyboardButton.setOnClickListener { showKeyboardDialog() }

        menuToggle.setOnClickListener {
            val shouldOpen = menuPanel.visibility != View.VISIBLE
            menuPanel.visibility = if (shouldOpen) View.VISIBLE else View.GONE
            if (shouldOpen) {
                menuPanel.post { updateMenuPosition() }
            }
        }
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        menuToggle.setOnTouchListener(::onMenuToggleTouch)

        menuOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                menuPanel.alpha = progress / 100f
                menuOpacityValue.text = "$progress%"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        val streamPreferences = getSharedPreferences("stream-settings", Context.MODE_PRIVATE)
        audioEnabled = streamPreferences.getBoolean("audio_enabled", true)
        updateAudioToggleText()
        streamQualitySetting = streamPreferences.getInt("quality", 65).coerceIn(0, 100)
        val savedBandwidthLimit = streamPreferences.getInt("bandwidth_mbps", 15)
        val isBandwidthSliderInitialized =
            streamPreferences.getBoolean("bandwidth_slider_initialized", false)
        bandwidthLimitMbps = if (!isBandwidthSliderInitialized && savedBandwidthLimit == 0) {
            15
        } else {
            savedBandwidthLimit.coerceIn(0, 50)
        }
        streamPreferences.edit()
            .putInt("bandwidth_mbps", bandwidthLimitMbps)
            .putBoolean("bandwidth_slider_initialized", true)
            .apply()
        streamQuality.progress = streamQualitySetting
        streamQualityValue.text = "$streamQualitySetting%"
        bandwidthLimit.progress = bandwidthLimitMbps
        bandwidthLimitValue.text = formatBandwidthLimit(bandwidthLimitMbps)
        streamQuality.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) {
                    return
                }
                streamQualitySetting = progress
                streamQualityValue.text = "$progress%"
                streamPreferences.edit().putInt("quality", progress).apply()
                scheduleStreamSettingsUpdate()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        bandwidthLimit.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    bandwidthLimitMbps = progress
                    bandwidthLimitValue.text = formatBandwidthLimit(progress)
                    streamPreferences.edit().putInt("bandwidth_mbps", progress).apply()
                    scheduleStreamSettingsUpdate()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        joystickView = JoystickView(this).apply {
            visibility = View.GONE
            onAxisChanged = { x, y ->
                joystickAxisX = x
                joystickAxisY = y
                mainHandler.removeCallbacks(joystickMoveRunnable)
                if (abs(x) >= JOYSTICK_DEAD_ZONE || abs(y) >= JOYSTICK_DEAD_ZONE) {
                    mainHandler.post(joystickMoveRunnable)
                }
            }
        }
        rootView.addView(
            joystickView,
            FrameLayout.LayoutParams(dp(184), dp(184), Gravity.BOTTOM or Gravity.START).apply {
                marginStart = dp(24)
                bottomMargin = dp(24)
            }
        )

        readDisplayInfo()
        discoveryReceiver = HostDiscoveryReceiver(this, ::onHostFound, ::showError)
        discoveryReceiver?.start()
        mainHandler.postDelayed(refreshRunnable, HOST_REFRESH_INTERVAL_MS)
        menuToggle.post { updateMenuPosition() }
    }

    private fun readDisplayInfo() {
        val displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            ?: throw IllegalStateException("Không đọc được màn hình")
        val currentMode = display.mode
        val mode = display.supportedModes
            .filter {
                it.physicalWidth == currentMode.physicalWidth &&
                    it.physicalHeight == currentMode.physicalHeight
            }
            .maxByOrNull { it.refreshRate }
            ?: currentMode
        displayWidth = maxOf(mode.physicalWidth, mode.physicalHeight)
        displayHeight = minOf(mode.physicalWidth, mode.physicalHeight)
        refreshRate = mode.refreshRate.roundToInt()

        densityDpi = resources.displayMetrics.densityDpi
        if (refreshRate <= 0) {
            refreshRate = 60
        }

        displayInfoView.text =
            "Màn hình: ${displayWidth}x${displayHeight} (tối đa ${refreshRate}Hz) " +
                "| stream ${streamFrameRate()} FPS | ${densityDpi} dpi"
        applyPreferredFrameRate(videoSurface)
    }

    private fun streamFrameRate(): Int =
        refreshRate.coerceIn(MIN_STREAM_FPS, MAX_STREAM_FPS)

    private fun applyPreferredFrameRate(surface: Surface?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            surface?.isValid == true
        ) {
            surface.setFrameRate(
                streamFrameRate().toFloat(),
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            )
        }
    }

    private fun connect(host: HostInfo) {
        if (displayWidth <= 0 || displayHeight <= 0) {
            showError(IllegalArgumentException("Không đọc được độ phân giải màn hình"))
            return
        }

        try {
            Thread {
                try {
                    val frameRate = streamFrameRate()
                    ConnectionRequester.request(
                        host,
                        displayWidth,
                        displayHeight,
                        frameRate,
                        streamQualitySetting,
                        bandwidthLimitMbps
                    )
                    remoteInputSender?.close()
                    remoteInputSender = RemoteInputSender(host, onError = { ex ->
                        Log.e("RemoteView.Input", "Không gửi được lệnh điều khiển", ex)
                        showError(
                            IOException(
                                "Không gửi được lệnh điều khiển tới Host. " +
                                    "Kiểm tra kết nối mạng.",
                                ex
                            )
                        )
                    })
                    connectedHost = host
                    runOnUiThread {
                        showStreamView()
                        startSessionStats()
                    }
                    startStreamReceiver(host, frameRate)
                } catch (ex: Exception) {
                    if (connectedHost == host) {
                        handleConnectionFailure(ex)
                    } else if (streamReceiver == null) {
                        showError(ex)
                    }
                }
            }.start()
        } catch (ex: Exception) {
            showError(ex)
        }
    }

    private fun startStreamReceiver(host: HostInfo, frameRate: Int) {
        val logFile = java.io.File(
            getExternalFilesDir(null) ?: filesDir,
            "logs/stream-performance.log"
        )
        val receiver = StreamReceiver(this, logFile, frameRate)
        receiver.setAudioEnabled(audioEnabled)
        streamReceiver = receiver
        Thread {
            receiver.receive(
                host,
                videoSurfaceProvider = { videoSurface?.takeIf { it.isValid } },
                onFrame = { bitmap -> queueFrame(host, bitmap) },
                onVideoFrameRendered = {
                    framesReceived.incrementAndGet()
                    runOnUiThread {
                        if (connectedHost == host && h264VideoActive) {
                            streamView.visibility = View.GONE
                        }
                    }
                },
                onVideoModeChanged = { enabled ->
                    runOnUiThread {
                        h264VideoActive = enabled
                        if (!enabled) {
                            streamView.visibility = View.VISIBLE
                        }
                    }
                },
                onBytesReceived = { frameSize ->
                    bytesReceived.addAndGet(frameSize.toLong())
                },
                onLatencyUpdated = { latency ->
                    latencyMilliseconds.set(latency ?: -1)
                },
                onPacketLossUpdated = { packetLoss ->
                    packetLossSnapshot.set(packetLoss)
                },
                onAudioBufferStatsUpdated = { bufferStats ->
                    audioPlaybackBufferStats.set(bufferStats)
                },
                onError = { ex ->
                    if (connectedHost == host) {
                        handleConnectionFailure(ex)
                    }
                }
            )
        }.start()
    }

    private fun handleConnectionFailure(ex: Exception) {
        runOnUiThread {
            connectedHost = null
            streamReceiver?.stop()
            streamReceiver = null
            remoteInputSender?.close()
            remoteInputSender = null
            clearFrameQueue()
            stopSessionStats()
            showHostMenu()
            showError(ex)
        }
    }

    private fun onHostFound(host: HostInfo) {
        runOnUiThread {
            hostLastSeen[host.address] = SystemClock.elapsedRealtime()
            val existing = hosts.indexOfFirst { it.address == host.address }
            if (existing >= 0) {
                hosts[existing] = host
            } else {
                hosts.add(host)
            }
            hostAdapter.notifyDataSetChanged()
            statusView.text = "Chạm host để tạo màn hình"
        }
    }

    private fun refreshHosts() {
        val now = SystemClock.elapsedRealtime()
        val staleHosts = hosts.filter {
            !manualHosts.contains(it.address) &&
                now - (hostLastSeen[it.address] ?: 0L) > HOST_REFRESH_INTERVAL_MS
        }
        if (staleHosts.isNotEmpty()) {
            hosts.removeAll(staleHosts.toSet())
            hostLastSeen.keys.removeAll(staleHosts.map { it.address }.toSet())
            hostAdapter.notifyDataSetChanged()
            statusView.text = "Danh sách host đã làm mới"
        }
    }

    private fun showManualHostDialog() {
        val input = EditText(this).apply {
            hint = "100.x.y.z hoặc host.tailnet.ts.net"
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        AlertDialog.Builder(this)
            .setTitle("Thêm host thủ công")
            .setView(input)
            .setPositiveButton("Thêm") { _, _ ->
                val address = input.text.toString().trim()
                if (!isValidHostAddress(address)) {
                    showError(IllegalArgumentException("IP hoặc tên host không hợp lệ"))
                    return@setPositiveButton
                }

                manualHosts.add(address)
                val host = HostInfo("Host thủ công (LAN/Tailscale)", address, 5002)
                val existing = hosts.indexOfFirst { it.address.equals(address, ignoreCase = true) }
                if (existing >= 0) {
                    hosts[existing] = host
                } else {
                    hosts.add(host)
                }
                hostAdapter.notifyDataSetChanged()
                statusView.text = "Đã thêm host thủ công"
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun isValidIpv4(address: String): Boolean {
        val parts = address.split('.')
        if (parts.size != 4) {
            return false
        }
        return parts.all { part ->
            part.isNotEmpty() &&
                part.length <= 3 &&
                part.all(Char::isDigit) &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    private fun isValidHostAddress(address: String): Boolean {
        if (isValidIpv4(address)) {
            return true
        }
        if (address.length !in 1..253 || address.contains(':')) {
            return false
        }
        return address.split('.').all { label ->
            label.length in 1..63 &&
                label.first().isLetterOrDigit() &&
                label.last().isLetterOrDigit() &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
    }

    private fun showStreamView() {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        h264VideoActive = false
        streamView.visibility = View.VISIBLE
        hostUi.visibility = View.GONE
        connectedUi.visibility = View.VISIBLE
        menuToggle.visibility = View.VISIBLE
        menuPanel.visibility = View.GONE
        statsView.visibility = if (statsVisible) View.VISIBLE else View.GONE
        updateControlModeUi()
        menuPanel.post { updateMenuPosition() }
        enterImmersiveMode()
    }

    private fun showHostMenu() {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        h264VideoActive = false
        streamView.visibility = View.GONE
        streamInputView.visibility = View.GONE
        joystickView.visibility = View.GONE
        controlMode = ControlMode.TOUCHPAD
        updateControlModeUi()
        mainHandler.removeCallbacks(joystickMoveRunnable)
        hostUi.visibility = View.VISIBLE
        connectedUi.visibility = View.GONE
        menuToggle.visibility = View.GONE
        menuPanel.visibility = View.GONE
        statsView.visibility = View.GONE
        menuPanel.post { updateMenuPosition() }
        exitImmersiveMode()
    }

    private fun showError(ex: Exception) {
        runOnUiThread {
            Toast.makeText(this, ex.message ?: ex.javaClass.simpleName, Toast.LENGTH_LONG).show()
        }
    }

    private fun disconnect() {
        val host = connectedHost
        connectedHost = null
        streamReceiver?.stop()
        streamReceiver = null
        remoteInputSender?.close()
        remoteInputSender = null
        clearFrameQueue()
        stopSessionStats()
        showHostMenu()
        statusView.text = "Đã ngắt kết nối"
        if (host != null) {
            notifyHostDisconnected(host)
        }
    }

    private fun notifyHostDisconnected(host: HostInfo) {
        Thread {
            try {
                ConnectionRequester.disconnect(host)
            } catch (ex: Exception) {
                showError(ex)
            }
        }.start()
    }

    private fun scheduleStreamSettingsUpdate() {
        mainHandler.removeCallbacks(streamSettingsRunnable)
        mainHandler.postDelayed(streamSettingsRunnable, STREAM_SETTINGS_DEBOUNCE_MS)
    }

    private fun toggleControlMode() {
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.removeCallbacks(joystickMoveRunnable)
        remoteInputSender?.releaseAll()
        rightButtonPressed = false
        touchMoved = false
        joystickAxisX = 0f
        joystickAxisY = 0f
        controlMode = when (controlMode) {
            ControlMode.TOUCHPAD -> ControlMode.JOYSTICK
            ControlMode.JOYSTICK -> ControlMode.DISABLED
            ControlMode.DISABLED -> ControlMode.TOUCHPAD
        }
        updateControlModeUi()
    }

    private fun updateControlModeUi() {
        controlModeButton.text = when (controlMode) {
            ControlMode.TOUCHPAD -> "Điều khiển: touchpad"
            ControlMode.JOYSTICK -> "Điều khiển: joystick"
            ControlMode.DISABLED -> "Điều khiển: tắt"
        }
        val connected = connectedHost != null
        streamInputView.visibility =
            if (connected && controlMode == ControlMode.TOUCHPAD) {
                View.VISIBLE
            } else {
                View.GONE
            }
        joystickView.visibility =
            if (connected && controlMode == ControlMode.JOYSTICK) {
                View.VISIBLE
            } else {
                View.GONE
            }
        keyboardButton.isEnabled = controlMode != ControlMode.DISABLED
    }

    private fun showKeyboardDialog() {
        if (controlMode == ControlMode.DISABLED) {
            return
        }
        val input = EditText(this).apply {
            hint = "Nhập nội dung để gửi tới Host"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(InputFilter.LengthFilter(128))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Bàn phím Host")
            .setView(input)
            .setPositiveButton("Gửi", null)
            .setNegativeButton("Đóng", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    remoteInputSender?.sendText(input.text.toString())
                    dialog.dismiss()
                } catch (ex: Exception) {
                    showError(ex)
                }
            }
            input.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
        dialog.show()
    }

    private fun onStreamTouch(view: View, event: MotionEvent): Boolean {
        if (controlMode != ControlMode.TOUCHPAD || connectedHost == null) {
            return false
        }
        return try {
            handleStreamTouchEvent(view, event)
        } catch (ex: RuntimeException) {
            Log.e("RemoteView.Input", "Lỗi khi xử lý thao tác chạm", ex)
            mainHandler.removeCallbacks(longPressRunnable)
            mainHandler.removeCallbacks(joystickMoveRunnable)
            rightButtonPressed = false
            joystickAxisX = 0f
            joystickAxisY = 0f
            showError(ex)
            true
        }
    }

    private fun handleStreamTouchEvent(view: View, event: MotionEvent): Boolean {
        if (!event.x.isFinite() || !event.y.isFinite()) {
            Log.w("RemoteView.Input", "Bỏ qua thao tác chạm có tọa độ không hợp lệ")
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                lastTouchX = event.x
                lastTouchY = event.y
                touchMoved = false
                rightButtonPressed = false
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.postDelayed(longPressRunnable, LONG_PRESS_DURATION_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - touchDownX) > touchSlop ||
                    abs(event.y - touchDownY) > touchSlop
                ) {
                    touchMoved = true
                    mainHandler.removeCallbacks(longPressRunnable)
                }
                if (touchMoved) {
                    sendTouchpadDelta(event.x - lastTouchX, event.y - lastTouchY)
                }
                lastTouchX = event.x
                lastTouchY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                if (touchMoved) {
                    sendTouchpadDelta(event.x - lastTouchX, event.y - lastTouchY)
                }
                if (rightButtonPressed) {
                    remoteInputSender?.setButton("RIGHT", false)
                    rightButtonPressed = false
                } else if (!touchMoved) {
                    view.performClick()
                    remoteInputSender?.setButton("LEFT", true)
                    remoteInputSender?.setButton("LEFT", false)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                if (rightButtonPressed) {
                    remoteInputSender?.setButton("RIGHT", false)
                    rightButtonPressed = false
                }
                return true
            }
        }
        return false
    }

    private fun sendTouchpadDelta(dx: Float, dy: Float) {
        remoteInputSender?.moveTouchpadBy(dx.roundToInt(), dy.roundToInt())
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (controlMode == ControlMode.DISABLED) {
            return super.onKeyDown(keyCode, event)
        }
        val virtualKey = toWindowsVirtualKey(keyCode) ?: return super.onKeyDown(keyCode, event)
        val sender = remoteInputSender ?: return super.onKeyDown(keyCode, event)
        sender.setKey(virtualKey, true)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (controlMode == ControlMode.DISABLED) {
            return super.onKeyUp(keyCode, event)
        }
        val virtualKey = toWindowsVirtualKey(keyCode) ?: return super.onKeyUp(keyCode, event)
        val sender = remoteInputSender ?: return super.onKeyUp(keyCode, event)
        sender.setKey(virtualKey, false)
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (controlMode != ControlMode.DISABLED &&
            event.action == MotionEvent.ACTION_MOVE &&
            event.isFromSource(InputDevice.SOURCE_JOYSTICK)
        ) {
            val x = event.getAxisValue(MotionEvent.AXIS_X).coerceIn(-1f, 1f)
            val y = event.getAxisValue(MotionEvent.AXIS_Y).coerceIn(-1f, 1f)
            if (abs(x) >= JOYSTICK_DEAD_ZONE || abs(y) >= JOYSTICK_DEAD_ZONE) {
                remoteInputSender?.moveBy(
                    (x * JOYSTICK_AXIS_SCALE).roundToInt(),
                    (y * JOYSTICK_AXIS_SCALE).roundToInt()
                )
            }
            return remoteInputSender != null
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun toWindowsVirtualKey(keyCode: Int): Int? {
        if (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
            return 'A'.code + keyCode - KeyEvent.KEYCODE_A
        }
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            return 0x30 + if (keyCode == KeyEvent.KEYCODE_0) {
                0
            } else {
                keyCode - KeyEvent.KEYCODE_1 + 1
            }
        }
        if (keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) {
            return 0x70 + keyCode - KeyEvent.KEYCODE_F1
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_START -> 0x0D
            KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_BUTTON_SELECT -> 0x09
            KeyEvent.KEYCODE_DEL -> 0x08
            KeyEvent.KEYCODE_FORWARD_DEL -> 0x2E
            KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> 0x1B
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A -> 0x20
            KeyEvent.KEYCODE_DPAD_UP -> 0x26
            KeyEvent.KEYCODE_DPAD_DOWN -> 0x28
            KeyEvent.KEYCODE_DPAD_LEFT -> 0x25
            KeyEvent.KEYCODE_DPAD_RIGHT -> 0x27
            KeyEvent.KEYCODE_HOME -> 0x24
            KeyEvent.KEYCODE_MOVE_END -> 0x23
            KeyEvent.KEYCODE_PAGE_UP -> 0x21
            KeyEvent.KEYCODE_PAGE_DOWN -> 0x22
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT,
            KeyEvent.KEYCODE_BUTTON_L1 -> 0x10
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT,
            KeyEvent.KEYCODE_BUTTON_R1 -> 0x11
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> 0x12
            KeyEvent.KEYCODE_BUTTON_X -> 'E'.code
            KeyEvent.KEYCODE_BUTTON_Y -> 'Q'.code
            KeyEvent.KEYCODE_BUTTON_L2 -> 'Z'.code
            KeyEvent.KEYCODE_BUTTON_R2 -> 'X'.code
            else -> null
        }
    }

    private fun toggleStats() {
        statsVisible = !statsVisible
        statsView.visibility = if (statsVisible) View.VISIBLE else View.GONE
        statsToggle.text = if (statsVisible) "Tắt thông số" else "Bật thông số"
        menuPanel.post { updateMenuPosition() }
    }

    private fun startSessionStats() {
        val now = SystemClock.elapsedRealtime()
        sessionStartedAt = now
        lastStatsUpdate = now
        framesReceived.set(0)
        bytesReceived.set(0L)
        latencyMilliseconds.set(-1)
        packetLossSnapshot.set(null)
        audioPlaybackBufferStats.set(null)
        lastFramesReceived = 0
        lastBytesReceived = 0L
        mainHandler.removeCallbacks(statsRunnable)
        updateSessionStatsText(0f, 0f, 0L)
        mainHandler.postDelayed(statsRunnable, STATS_INTERVAL_MS)
    }

    private fun stopSessionStats() {
        mainHandler.removeCallbacks(statsRunnable)
        latencyMilliseconds.set(-1)
        packetLossSnapshot.set(null)
        audioPlaybackBufferStats.set(null)
        updateSessionStatsText(0f, 0f, 0L)
    }

    private fun updateSessionStats() {
        val now = SystemClock.elapsedRealtime()
        val intervalMs = now - lastStatsUpdate
        val currentFrames = framesReceived.get()
        val currentBytes = bytesReceived.get()
        val latency = latencyMilliseconds.get()
        val fps = if (intervalMs > 0) {
            (currentFrames - lastFramesReceived) * 1_000f / intervalMs
        } else {
            0f
        }
        val bytesPerSecond = if (intervalMs > 0) {
            (currentBytes - lastBytesReceived) * 1_000f / intervalMs
        } else {
            0f
        }
        val sessionSeconds = (now - sessionStartedAt) / 1_000L

        updateSessionStatsText(fps, bytesPerSecond, sessionSeconds, latency)
        lastStatsUpdate = now
        lastFramesReceived = currentFrames
        lastBytesReceived = currentBytes
    }

    private fun updateSessionStatsText(
        fps: Float,
        bytesPerSecond: Float,
        sessionSeconds: Long,
        latency: Long = latencyMilliseconds.get(),
        packetLoss: PacketLossSnapshot? = packetLossSnapshot.get(),
        audioBuffer: AudioBufferStats? = audioPlaybackBufferStats.get()
    ) {
        val speedKbps = bytesPerSecond * 8f / 1_000f
        val speedText = if (speedKbps >= 1_000f) {
            String.format(Locale.US, "%.2f Mbps", speedKbps / 1_000f)
        } else {
            String.format(Locale.US, "%.0f Kbps", speedKbps)
        }
        val fpsText = String.format(Locale.US, "%.1f", fps)
        val latencyText = if (latency >= 0) "$latency ms" else "--"
        val packetLossText = packetLoss?.let {
            String.format(
                Locale.US,
                "%.1f%% (%d/%d)",
                it.percentage,
                it.lostProbes,
                it.totalProbes
            )
        } ?: "--"
        val audioTrackQueueText = audioBuffer?.let {
            "${it.queuedTrackMs}/${it.trackBufferMs}/${it.trackCapacityMs} ms"
        } ?: "--"
        val audioSocketQueueText = audioBuffer?.let { "${it.queuedSocketMs} ms" } ?: "--"
        val audioCaptureToTrackText = audioBuffer?.let {
            "${it.captureToTrackMs} ms"
        } ?: "--"
        statsView.text =
            "FPS: $fpsText\nTốc độ mạng: $speedText\nRTT: $latencyText\n" +
                "Mất gói: $packetLossText\n" +
                "Audio queue (track/TCP): $audioTrackQueueText / $audioSocketQueueText\n" +
                "Audio capture-to-track: $audioCaptureToTrackText\n" +
                "Phiên: ${formatDuration(sessionSeconds)}"
    }

    private fun toggleAudio() {
        audioEnabled = !audioEnabled
        getSharedPreferences("stream-settings", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("audio_enabled", audioEnabled)
            .apply()
        updateAudioToggleText()
        streamReceiver?.setAudioEnabled(audioEnabled)
        if (!audioEnabled) {
            audioPlaybackBufferStats.set(null)
        }
    }

    private fun updateAudioToggleText() {
        audioToggle.text = if (audioEnabled) "Âm thanh: bật" else "Âm thanh: tắt"
    }

    private fun formatDuration(seconds: Long): String {
        val minutes = seconds / 60L
        val remainingSeconds = seconds % 60L
        return String.format(Locale.US, "%02d:%02d", minutes, remainingSeconds)
    }

    private fun formatBandwidthLimit(megabitsPerSecond: Int): String =
        if (megabitsPerSecond == 0) {
            "Không giới hạn"
        } else {
            "$megabitsPerSecond Mbps"
        }

    private fun queueFrame(host: HostInfo, bitmap: Bitmap) {
        if (connectedHost != host) {
            bitmap.recycle()
            return
        }

        val oldPending = synchronized(frameLock) {
            val previous = pendingBitmap
            pendingBitmap = bitmap
            pendingHost = host
            if (!frameScheduled) {
                frameScheduled = true
                mainHandler.post(drawLatestFrameRunnable)
            }
            previous
        }
        oldPending?.recycle()
    }

    private fun drawLatestFrame() {
        val frame = synchronized(frameLock) {
            frameScheduled = false
            val bitmap = pendingBitmap
            pendingBitmap = null
            val host = pendingHost
            pendingHost = null
            Pair(bitmap, host)
        }

        val bitmap = frame.first
        val host = frame.second
        if (bitmap == null || host == null) {
            return
        }
        if (connectedHost != host) {
            bitmap.recycle()
            return
        }

        framesReceived.incrementAndGet()
        val previous = displayedBitmap
        streamView.setImageBitmap(bitmap)
        displayedBitmap = bitmap
        previous?.recycle()
    }

    private fun clearFrameQueue() {
        mainHandler.removeCallbacks(drawLatestFrameRunnable)
        synchronized(frameLock) {
            pendingBitmap?.recycle()
            pendingBitmap = null
            pendingHost = null
            frameScheduled = false
        }
        displayedBitmap?.recycle()
        displayedBitmap = null
        streamView.setImageDrawable(null)
    }

    private fun enterImmersiveMode() {
        window.addFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.apply {
                hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    private fun exitImmersiveMode() {
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(true)
            window.insetsController?.show(
                WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
            )
        }
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        window.decorView.systemUiVisibility = 0
    }

    private fun onMenuToggleTouch(view: View, event: MotionEvent): Boolean {
        val params = view.layoutParams as? FrameLayout.LayoutParams ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartRawX = event.rawX
                dragStartRawY = event.rawY
                dragStartLeft = params.leftMargin
                dragStartTop = params.topMargin
                draggedMenuIcon = false
                (view.parent as? ViewParent)?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val deltaX = event.rawX - dragStartRawX
                val deltaY = event.rawY - dragStartRawY
                if (abs(deltaX) > touchSlop || abs(deltaY) > touchSlop) {
                    draggedMenuIcon = true
                }
                if (draggedMenuIcon) {
                    moveMenuToggle(params, deltaX, deltaY)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!draggedMenuIcon) {
                    view.performClick()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                draggedMenuIcon = false
                return true
            }
        }
        return false
    }

    private fun moveMenuToggle(params: FrameLayout.LayoutParams, deltaX: Float, deltaY: Float) {
        val parent = menuToggle.parent as? View ?: return
        val maxLeft = (parent.width - menuToggle.width).coerceAtLeast(0)
        val maxTop = (parent.height - menuToggle.height).coerceAtLeast(0)
        params.leftMargin = (dragStartLeft + deltaX.roundToInt()).coerceIn(0, maxLeft)
        params.topMargin = (dragStartTop + deltaY.roundToInt()).coerceIn(0, maxTop)
        menuToggle.layoutParams = params
        updateMenuPosition()
    }

    private fun updateMenuPosition() {
        val iconParams = menuToggle.layoutParams as? FrameLayout.LayoutParams ?: return
        val panelParams = menuPanel.layoutParams as? FrameLayout.LayoutParams ?: return
        val parent = menuToggle.parent as? View ?: return
        val panelWidth = if (menuPanel.width > 0) menuPanel.width else dp(220)
        val panelHeight = if (menuPanel.height > 0) menuPanel.height else dp(120)
        val gap = dp(8)
        val rightSide = iconParams.leftMargin + menuToggle.width + gap
        val leftSide = iconParams.leftMargin - panelWidth - gap
        val desiredLeft = if (rightSide + panelWidth <= parent.width) rightSide else leftSide
        val maxLeft = (parent.width - panelWidth).coerceAtLeast(0)
        val maxTop = (parent.height - panelHeight).coerceAtLeast(0)

        panelParams.leftMargin = desiredLeft.coerceIn(0, maxLeft)
        panelParams.topMargin = iconParams.topMargin.coerceIn(0, maxTop)
        panelParams.gravity = Gravity.TOP or Gravity.START
        menuPanel.layoutParams = panelParams
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        menuToggle.post {
            val params = menuToggle.layoutParams as? FrameLayout.LayoutParams
            if (params != null) {
                val parent = menuToggle.parent as? View
                if (parent != null) {
                    params.leftMargin = params.leftMargin.coerceIn(
                        0,
                        (parent.width - menuToggle.width).coerceAtLeast(0)
                    )
                    params.topMargin = params.topMargin.coerceIn(
                        0,
                        (parent.height - menuToggle.height).coerceAtLeast(0)
                    )
                    menuToggle.layoutParams = params
                }
            }
            updateMenuPosition()
            if (isStreamVisible()) {
                enterImmersiveMode()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isStreamVisible()) {
            enterImmersiveMode()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isStreamVisible()) {
            enterImmersiveMode()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.removeCallbacks(statsRunnable)
        mainHandler.removeCallbacks(streamSettingsRunnable)
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.removeCallbacks(joystickMoveRunnable)
        clearFrameQueue()
        streamReceiver?.stop()
        remoteInputSender?.close()
        remoteInputSender = null
        videoSurface?.release()
        videoSurface = null
        connectedHost?.let(::notifyHostDisconnected)
        connectedHost = null
        discoveryReceiver?.stop()
        super.onDestroy()
    }

    private fun isStreamVisible(): Boolean {
        return streamView.visibility == View.VISIBLE || h264VideoActive
    }

    companion object {
        private const val MIN_STREAM_FPS = 30
        private const val MAX_STREAM_FPS = 90
        private const val LONG_PRESS_DURATION_MS = 500L
        private const val JOYSTICK_DEAD_ZONE = 0.12f
        private const val JOYSTICK_AXIS_SCALE = 1_000
        private const val JOYSTICK_REPEAT_INTERVAL_MS = 30L
        private const val HOST_REFRESH_INTERVAL_MS = 2_000L
        private const val STATS_INTERVAL_MS = 1_000L
        private const val STREAM_SETTINGS_DEBOUNCE_MS = 150L
    }
}
