package com.openxcloud.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.InputDevice
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.openxcloud.R
import com.openxcloud.api.XCloudApiClient
import com.openxcloud.diagnostics.Diagnostics
import com.openxcloud.auth.AuthRepository
import com.openxcloud.input.GamepadFrame
import com.openxcloud.input.GamepadInputHandler
import com.openxcloud.webrtc.StreamStats
import com.openxcloud.webrtc.XCloudWebRtcClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.SurfaceViewRenderer
import java.util.Locale

/**
 * Full-screen zero-WebView native xCloud stream activity.
 * Renders directly onto a hardware SurfaceViewRenderer with a toggleable minimal HUD,
 * polished dark-glass overlay menu, and graceful session teardown (both on in-game quit
 * and via View + Menu -> Quit & End Cloud Session).
 */
class StreamActivity : AppCompatActivity() {
    companion object {
        /** A stick has to be pushed this far before it counts as a press of the D-pad. */
        private const val STICK_THRESHOLD = 0.55f

        private const val TAG = "XCloudStream"
        const val EXTRA_HOST = "host"
        const val EXTRA_FALLBACK_HOST = "fallback_host"
        const val EXTRA_GS_TOKEN = "gs_token"
        const val EXTRA_TITLE_ID = "title_id"
        const val EXTRA_PRODUCT_ID = "product_id"
        const val EXTRA_TITLE_NAME = "title_name"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_BITRATE_KBPS = "bitrate_kbps"
        const val EXTRA_HUD = "hud"
        const val EXTRA_RUMBLE = "rumble"
        const val EXTRA_DEADZONE = "deadzone"
        const val EXTRA_LANGUAGE = "language"
        const val EXTRA_FIT = "fit"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val api = XCloudApiClient()

    private lateinit var surfaceView: SurfaceViewRenderer
    /** The Vulkan path's window and compositor; null while the GL renderer is the one in use. */
    private var vulkanView: android.view.SurfaceView? = null
    private var vulkanSink: com.openxcloud.video.VulkanVideoSink? = null
    private var vulkanEgl: org.webrtc.EglBase? = null
    private lateinit var hudView: TextView
    private var lastFrameWidth = 0
    private var lastFrameHeight = 0
    /** The stats line, kept so tapping the pill away and back restores the latest numbers. */
    private var hudLine = ""
    private var hudCollapsed = false
    private lateinit var statusCard: LinearLayout
    private lateinit var statusSpinner: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var statusSubtext: TextView
    private lateinit var statusDetail: TextView
    private lateinit var menuOverlay: LinearLayout
    private lateinit var menuStatsView: TextView
    private lateinit var sessionMenuOverlay: ScrollView
    private lateinit var sessionMenuList: LinearLayout
    private lateinit var confirmOverlay: FrameLayout
    private lateinit var sessionPill: TextView
    private lateinit var touchControls: TouchControlsView
    private lateinit var inputHandler: GamepadInputHandler
    private var textInputDialog: AlertDialog? = null
    private var pendingTextInput: com.openxcloud.input.TextInputRequest? = null
    private var textInputDelivered = false

    private var webrtcClient: XCloudWebRtcClient? = null
    private var host = ""
    /** The region the service calls its default, tried when the chosen one does not answer. */
    private var fallbackHost = ""
    private var gsToken = ""
    private var sessionPath: String? = null
    private var hudVisible = true
    private lateinit var settings: SettingsStore
    private var editingPad = false
    private var lastVirtualFrame = GamepadFrame()
    private lateinit var rootView: FrameLayout
    private var language = AppLanguage.ENGLISH
    private var fit = StreamFit.FIT
    private var exiting = false

    /** True once the session is delivering media; before that there is no frame to wait for. */
    @Volatile
    private var streamConnected = false

    /** The direction the left stick was last pushed, so a held stick moves focus once. */
    private var stickDirection = 0

    private var productId = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Maximised: the game gets the whole panel, no navigation or status bar.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).let { bars ->
            bars.hide(WindowInsetsCompat.Type.systemBars())
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        runCatching { window.setSustainedPerformanceMode(true) }

        settings = SettingsStore(this)
        Skin.apply(settings.theme, this)
        hudVisible = intent?.getBooleanExtra(EXTRA_HUD, true) ?: true
        language = AppLanguage.entries
            .firstOrNull { it.tag == intent?.getStringExtra(EXTRA_LANGUAGE) } ?: AppLanguage.ENGLISH
        fit = StreamFit.entries
            .firstOrNull { it.name == intent?.getStringExtra(EXTRA_FIT) } ?: StreamFit.FIT
        host = intent?.getStringExtra(EXTRA_HOST).orEmpty()
        fallbackHost = intent?.getStringExtra(EXTRA_FALLBACK_HOST).orEmpty()
        gsToken = intent?.getStringExtra(EXTRA_GS_TOKEN).orEmpty()
        val titleId = intent?.getStringExtra(EXTRA_TITLE_ID).orEmpty()
        productId = intent?.getStringExtra(EXTRA_PRODUCT_ID).orEmpty()
        val titleName = intent?.getStringExtra(EXTRA_TITLE_NAME).orEmpty()
        val width = intent?.getIntExtra(EXTRA_WIDTH, 1920) ?: 1920
        val height = intent?.getIntExtra(EXTRA_HEIGHT, 1080) ?: 1080
        val bitrateKbps = intent?.getIntExtra(EXTRA_BITRATE_KBPS, 12000) ?: 12000

        inputHandler = GamepadInputHandler(
            stickDeadzone = intent?.getFloatExtra(EXTRA_DEADZONE, 0.06f) ?: 0.06f,
            onMenuChord = { runOnUiThread { if (!exiting) toggleMenuOverlay() } },
            onStickMenuChord = {
                runOnUiThread {
                    if (!exiting && visiblePanel() == null) toggleSessionMenu()
                }
            },
        )

        try {
            buildStream(titleName, titleId, width, height, bitrateKbps)
            watchControllers()
        } catch (t: Throwable) {
            // Never die on the way into a session: show what happened and let the user go back.
            Log.e(TAG, "Stream setup failed", t)
            com.openxcloud.OpenXCloudApp.record(this, Thread.currentThread(), t)
            showSetupFailure(t)
        }
    }

    private fun t(key: String): String = Strings.of(language)(key)

    private fun buildStream(titleName: String, titleId: String, width: Int, height: Int, bitrateKbps: Int) {
        buildUi(titleName)

        val client = XCloudWebRtcClient(
            context = this,
            api = api,
            scope = scope,
            renderer = surfaceView,
            alternateSink = vulkanSink,
            inputHandler = inputHandler,
            width = width,
            height = height,
            maxBitrateKbps = bitrateKbps,
            rumbleEnabled = intent?.getBooleanExtra(EXTRA_RUMBLE, true) ?: true,
            isHudEnabled = { hudVisible || menuOverlay.visibility == View.VISIBLE },
            // The transport reports keys now; anything else is already display text.
            onStatus = { msg ->
                runOnUiThread { updateStatus(if (msg.startsWith("status.")) t(msg) else msg) }
            },
            onStats = { stats -> runOnUiThread { renderHud(stats) } },
            onTextInput = { request -> runOnUiThread { showTextInputDialog(request) } },
            onTextInputCancelled = { id -> runOnUiThread { withdrawTextInput(id) } },
            sharedEglBase = vulkanEgl,
            onSessionEnded = { reason, graceful ->
                runOnUiThread {
                    if (exiting) return@runOnUiThread
                    if (graceful) {
                        // In-game quit (or cloud session closed cleanly): smoothly return to library
                        exiting = true
                        menuOverlay.visibility = View.GONE
                        updateStatus(reason, t("stream.returning"), showSpinner = true)
                        scope.launch {
                            stopVideoSink()
                            webrtcClient?.close()
                            delay(850L)
                            finish()
                        }
                    } else {
                        updateStatus(reason, t("stream.cancel"), showSpinner = false)
                        menuOverlay.visibility = View.VISIBLE
                        menuOverlay.getChildAt(2)?.requestFocus()
                    }
                }
            },
        )
        if (vulkanSink == null) client.initRenderer(fillScreen = fit == StreamFit.FILL)
        webrtcClient = client
        startRendererDiagnostics()
        val sink = vulkanSink
        if (sink != null) {
            // A driver that refuses the compositor must not leave a black picture: hand the track
            // back to WebRTC's renderer as soon as the compositor says it cannot start.
            sink.onUnavailable = { runOnUiThread { if (!exiting) fallBackToGlRenderer() } }
            // Belt and braces: if frames are arriving but nothing has been presented a few seconds
            // later, the same fallback. The clock only starts once the stream actually delivers.
            scope.launch {
                // A cloud session can take half a minute to hand over its first frame. Judging the
                // compositor before then only proved that the game had not started yet, and sent a
                // session that was about to work down the GL path — a black screen with no reason
                // in the log. The clocks below start when the connection does.
                var waitingForStream = 0L
                while (!streamConnected && waitingForStream < 180000L && !exiting) {
                    delay(250)
                    waitingForStream += 250
                }
                if (exiting) return@launch
                // Give the compositor real frames and real time before judging it: it needs a few
                // dozen frames and a second or two of presentation before its stats mean anything.
                var waited = 0L
                while (waited < 20000L && sink.frames < 45L && !exiting) {
                    delay(200)
                    waited += 200
                }
                var blind = 0L
                while (blind < 8000L && !exiting) {
                    if (sink.isPresenting()) return@launch
                    delay(250)
                    blind += 250
                }
                if (!exiting) fallBackToGlRenderer()
            }
        }

        val authRepo = AuthRepository(this)
        scope.launch {
            try {
                updateStatus(
                    t("stream.launching").format(titleName),
                    t("stream.adsNotice") + "  •  " + t("stream.cancel"),
                    showSpinner = true,
                )
                val started = System.currentTimeMillis()
                val session = try {
                    api.startCloudSession(host, gsToken, titleId, width, height)
                } catch (error: Exception) {
                    // A forced region whose host does not answer must not cost the session: the
                    // service's own default region takes over.
                    val alternative = fallbackHost
                    if (alternative.isBlank() || alternative == host) throw error
                    Diagnostics.event(
                        "region $host failed (" + (error.message ?: "unknown") + "), retrying on $alternative",
                    )
                    host = alternative
                    api.startCloudSession(host, gsToken, titleId, width, height)
                }
                sessionPath = session.sessionPath
                EntitlementStore(this@StreamActivity).markOwned(productId, titleId)
                Diagnostics.event("session created ${session.sessionPath} in ${System.currentTimeMillis() - started}ms")
                api.waitForProvisioned(
                    host = host,
                    gsToken = gsToken,
                    sessionPath = session.sessionPath,
                    fetchMsalTransferToken = { authRepo.getMsalTransferToken() },
                ) {
                    runOnUiThread {
                        updateStatus(
                            t("stream.provisioning"),
                            t("stream.adsNotice") + "  •  " + t("stream.cancel"),
                            showSpinner = true,
                        )
                    }
                }
                Diagnostics.event("blade provisioned after ${System.currentTimeMillis() - started}ms")
                client.connect(host, gsToken, session.sessionPath)
                val codec = client.videoCodec.ifBlank { "codec ?" }
                streamConnected = true
                Diagnostics.event("webrtc connected after ${System.currentTimeMillis() - started}ms, codec $codec")
                if (!exiting) {
                    updateStatus(titleName, t("stream.adsNotice"), showSpinner = false)
                    statusDetail.text = "$codec  \u2022  ${width}x${height}"
                    statusDetail.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                if (exiting) return@launch
                Log.e(TAG, "Stream startup failed", e)
                val message = e.message.orEmpty()
                Diagnostics.event("stream startup failed: $message")
                if (message.contains("NoEntitlement", ignoreCase = true)) {
                    // The service is the authority on ownership: remember the refusal so the
                    // library stops offering the title.
                    EntitlementStore(this@StreamActivity).markBlocked(productId, titleId)
                    updateStatus(t("stream.noEntitlement"), t("stream.noEntitlementHint"), showSpinner = false)
                } else {
                    updateStatus(t("stream.failed"), message, showSpinner = false)
                }
                menuOverlay.visibility = View.VISIBLE
            }
        }
    }

    private fun showSetupFailure(error: Throwable) {
        val message = TextView(this).apply {
            text = t("stream.failed") + "\n\n" + (error.message ?: error.javaClass.simpleName)
            setTextColor(android.graphics.Color.WHITE)
            textSize = 15f
            setBackgroundColor(android.graphics.Color.BLACK)
            setPadding(48, 96, 48, 96)
            gravity = Gravity.CENTER
        }
        setContentView(message)
    }

    /**
     * The session follows the device: a turn re-places the picture and keeps the session running,
     * because the activity handles the configuration change itself instead of being recreated.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Diagnostics.event(
            "stream rotated: " + newConfig.orientation.let { if (it == Configuration.ORIENTATION_LANDSCAPE) "landscape" else "portrait" },
        )
        applyVideoFit()
        if (::rootView.isInitialized) rootView.post { if (!exiting) applyVideoFit() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (exiting) return true

        // An open panel owns the controller: nothing of it may reach the game, and every control
        // in it has to be reachable — the quit prompt included.
        val panel = visiblePanel()
        if (panel != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        val focused = currentFocus
                        if (focused == null) focusFirstIn(panel) else focused.performClick()
                        return true
                    }
                    KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_START -> {
                        closePanel(panel)
                        return true
                    }
                }
                val direction = when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                    KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                    KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                    KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                    else -> 0
                }
                if (direction != 0) {
                    moveFocusIn(panel, direction)
                    return true
                }
            }
            return true
        }

        // Physical gamepad keys go straight to xCloud (including B button, which Android maps to BACK if unhandled)
        if (inputHandler.isGamepadSource(event.source) && inputHandler.onKeyEvent(event)) {
            return true
        }
        // TV remote Back opens our native menu overlay (or exits cleanly if still connecting)
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            toggleMenuOverlay()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val panel = if (exiting) null else visiblePanel()
        if (panel != null) {
            // The left stick walks an open panel instead of the game.
            if (event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK &&
                event.action == MotionEvent.ACTION_MOVE
            ) {
                val x = event.getAxisValue(MotionEvent.AXIS_HAT_X)
                    .takeIf { it != 0f } ?: event.getAxisValue(MotionEvent.AXIS_X)
                val y = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
                    .takeIf { it != 0f } ?: event.getAxisValue(MotionEvent.AXIS_Y)
                val direction = when {
                    x <= -STICK_THRESHOLD -> View.FOCUS_LEFT
                    x >= STICK_THRESHOLD -> View.FOCUS_RIGHT
                    y <= -STICK_THRESHOLD -> View.FOCUS_UP
                    y >= STICK_THRESHOLD -> View.FOCUS_DOWN
                    else -> 0
                }
                if (direction != stickDirection) {
                    stickDirection = direction
                    if (direction != 0) moveFocusIn(panel, direction)
                }
                if (direction != 0) return true
            }
            return super.dispatchGenericMotionEvent(event)
        }
        if (!exiting && inputHandler.onGenericMotionEvent(event)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching {
            (getSystemService(Context.INPUT_SERVICE) as? InputManager)
                ?.unregisterInputDeviceListener(padListener)
        }
        val path = sessionPath
        sessionPath = null
        inputHandler.clearVirtualState()
        runCatching { textInputDialog?.dismiss() }
        textInputDialog = null
        pendingTextInput = null
        Diagnostics.event("stream activity destroyed")
        stopVideoSink()
        webrtcClient?.close()
        vulkanEgl = null
        if (path != null) {
            CoroutineScope(Dispatchers.IO).launch {
                api.stopSession(host, gsToken, path)
            }
        }
        scope.cancel()
    }

    private fun askToQuit() {
        menuOverlay.visibility = View.GONE
        sessionMenuOverlay.visibility = View.GONE
        confirmOverlay.removeAllViews()
        confirmOverlay.addView(buildQuitPrompt())
        confirmOverlay.visibility = View.VISIBLE
        raiseChrome()
        confirmOverlay.post { focusFirstIn(confirmOverlay) }
    }

    private fun dismissQuitPrompt() {
        confirmOverlay.visibility = View.GONE
        confirmOverlay.removeAllViews()
    }

    private fun buildQuitPrompt(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(Skin.corner(16)).toFloat()
                setColor(Skin.color("#EE0F1522"))
                setStroke(dp(1), Skin.color("#334155"))
            }
            setPadding(dp(28), dp(22), dp(28), dp(20))
            isClickable = true
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            layoutParams = FrameLayout.LayoutParams(
                dp(380),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
        }
        card.addView(
            TextView(this).apply {
                text = t("stream.exitTitle")
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Skin.color("#F8FAFC"))
            },
        )
        card.addView(
            TextView(this).apply {
                text = t("stream.exitMessage")
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(Skin.color("#94A3B8"))
                setPadding(0, dp(6), 0, dp(16))
            },
        )
        card.addView(makeMenuButton(t("stream.exitYes"), destructive = true) {
            Diagnostics.event("session exit confirmed")
            dismissQuitPrompt()
            quitStreamGracefully()
        })
        card.addView(makeMenuButton(t("stream.exitNo")) { dismissQuitPrompt() })
        return card
    }

    /** Native Android keyboard for an xCloud ShowVirtualKeyboard prompt. */
    private fun showTextInputDialog(request: com.openxcloud.input.TextInputRequest) {
        if (exiting) return
        pendingTextInput?.let { old ->
            if (!textInputDelivered) webrtcClient?.cancelTextInput(old.id)
        }
        runCatching { textInputDialog?.dismiss() }
        pendingTextInput = request
        textInputDelivered = false
        val edit = EditText(this).apply {
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = when (request.inputScope) {
                1 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                5 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                29, 32 -> InputType.TYPE_CLASS_NUMBER
                31 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            if (request.maxLength > 0) {
                filters = arrayOf(InputFilter.LengthFilter(request.maxLength.coerceAtMost(2048)))
            }
            if (request.defaultText.isNotEmpty()) {
                setText(request.defaultText)
                setSelection(request.defaultText.length)
            }
            if (request.description.isNotBlank()) {
                hint = request.description
            }
            setTextColor(Skin.color("#F8FAFC"))
            setHintTextColor(Skin.color("#94A3B8"))
        }
        textInputDialog = AlertDialog.Builder(this)
            .setTitle(request.title.ifBlank { request.description.ifBlank { t("stream.textInput") } })
            .setView(edit)
            .setPositiveButton(t("stream.textSend")) { _, _ ->
                val text = edit.text?.toString().orEmpty()
                finishTextInput(accepted = true, text = text)
            }
            .setNegativeButton(t("stream.textCancel")) { _, _ ->
                finishTextInput(accepted = false, text = "")
            }
            .setOnCancelListener { finishTextInput(accepted = false, text = "") }
            .create()
        textInputDialog?.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        textInputDialog?.show()
        edit.requestFocus()
        edit.post {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }
        Diagnostics.event("native keyboard shown for game text prompt")
    }

    private fun finishTextInput(accepted: Boolean, text: String) {
        if (textInputDelivered) return
        val request = pendingTextInput ?: return
        textInputDelivered = true
        pendingTextInput = null
        if (accepted) webrtcClient?.completeTextInput(request.id, text)
        else webrtcClient?.cancelTextInput(request.id)
        textInputDialog = null
        Diagnostics.event("native keyboard " + if (accepted) "sent" else "cancelled")
    }

    private fun withdrawTextInput(id: String) {
        if (pendingTextInput?.id != id) return
        textInputDelivered = true
        pendingTextInput = null
        runCatching { textInputDialog?.dismiss() }
        textInputDialog = null
        Diagnostics.event("native keyboard withdrawn by the server")
    }

    /** Copies the display facts a fit bug needs, so they can be pasted into an issue. */
    private fun copyScreenInfo() {
        val metrics = resources.displayMetrics
        val report = buildString {
            append("open-xCloud screen\n")
            append("px=").append(metrics.widthPixels).append("x").append(metrics.heightPixels)
            append(" dp=").append((metrics.widthPixels / metrics.density).toInt())
            append("x").append((metrics.heightPixels / metrics.density).toInt())
            append(" density=").append("%.2f".format(metrics.density))
            append(" dpi=").append(metrics.densityDpi)
            runCatching {
                val manager = getSystemService(WINDOW_SERVICE) as WindowManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val maximum = manager.maximumWindowMetrics.bounds
                    val current = manager.currentWindowMetrics.bounds
                    append("\nmax=").append(maximum.width()).append("x").append(maximum.height())
                    append(" window=").append(current.width()).append("x").append(current.height())
                }
            }
            runCatching {
                val insets = window.decorView.rootWindowInsets
                if (insets != null) {
                    val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                    val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
                    append("\nbars=").append(bars.left).append(',').append(bars.top).append(',')
                        .append(bars.right).append(',').append(bars.bottom)
                    append(" cutout=").append(cutout.left).append(',').append(cutout.top).append(',')
                        .append(cutout.right).append(',').append(cutout.bottom)
                }
            }
            runCatching {
                @Suppress("DEPRECATION")
                val real = android.graphics.Point().also { windowManager.defaultDisplay.getRealSize(it) }
                append("\nreal=").append(real.x).append("x").append(real.y)
            }
            append("\nfit=").append(fit.name)
            append(" box=").append(ScreenFit.fitted(surfaceView.resources.displayMetrics.widthPixels, surfaceView.resources.displayMetrics.heightPixels).let { it.first.toString() + "x" + it.second })
            append(" surface=").append(surfaceView.width).append("x").append(surfaceView.height)
            val location = IntArray(2)
            surfaceView.getLocationOnScreen(location)
            append(" at=").append(location[0]).append(',').append(location[1])
            append(" scale=").append("%.2f".format(surfaceView.scaleX)).append('x')
                .append("%.2f".format(surfaceView.scaleY))
            if (::rootView.isInitialized) {
                append("\nroot=").append(rootView.width).append("x").append(rootView.height)
            }
            val decor = window.decorView
            append(" decor=").append(decor.width).append("x").append(decor.height)
            val bars = window.decorView.rootWindowInsets
            if (bars != null) {
                val system = bars.getInsets(WindowInsetsCompat.Type.systemBars())
                val cutout = bars.getInsets(WindowInsetsCompat.Type.displayCutout())
                append(" insets=").append(system.left).append(',').append(system.top).append(',')
                    .append(system.right).append(',').append(system.bottom)
                append(" cutout=").append(cutout.left).append(',').append(cutout.top).append(',')
                    .append(cutout.right).append(',').append(cutout.bottom)
            }
            append("\nvideo=").append(lastFrameWidth).append('x').append(lastFrameHeight)
            append(" rotation=").append(windowManager.defaultDisplay.rotation)
            append(" density=").append("%.2f".format(resources.displayMetrics.density))
        }
        runCatching {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("open-xCloud screen", report))
            Toast.makeText(this, t("settings.copied"), Toast.LENGTH_SHORT).show()
        }
        Diagnostics.event("screen info copied: " + report.replace("\n", " | "))
        sessionMenuOverlay.visibility = View.GONE
    }

    private fun quitStreamGracefully() {
        if (exiting) return
        exiting = true
        menuOverlay.visibility = View.GONE
        sessionMenuOverlay.visibility = View.GONE
        Diagnostics.event("session exit requested")
        updateStatus(t("stream.quit"), t("stream.returning"), showSpinner = true)
        val path = sessionPath
        sessionPath = null
        scope.launch {
            // Let the last frame drain before the peer connection and its EGL context go away.
            delay(220)
            stopVideoSink()
            webrtcClient?.close()
            if (path != null) {
                withTimeoutOrNull(1500L) {
                    api.stopSession(host, gsToken, path)
                }
            }
            delay(150)
            finish()
        }
    }

    private fun buildUi(titleName: String) {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        surfaceView = SurfaceViewRenderer(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            )
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            holder.surface.setFrameRate(
                                60f,
                                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                                Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                            )
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            holder.surface.setFrameRate(60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                        }
                    }
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
            })
        }
        val useVulkan = settings.renderer == "VULKAN" &&
            runCatching { com.openxcloud.video.VulkanVideoSink.isSupported() }.getOrDefault(false)
        if (useVulkan) {
            val vk = android.view.SurfaceView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER,
                )
            }
            vulkanView = vk
            surfaceView.visibility = View.GONE
            root.addView(surfaceView)
            root.addView(vk)
            // The decoders hand out textures that live in one EGL context: the frame sink must
            // draw with that same context or it blits an empty texture.
            val shared = org.webrtc.EglBase.create().also { vulkanEgl = it }
            val sink = com.openxcloud.video.VulkanVideoSink(shared) { line -> Diagnostics.event(line) }
            // Frame generation is part of what the Vulkan path is: there is no Vulkan without it.
            sink.setFrameGeneration(com.openxcloud.video.VulkanVideoSink.FG_X2)
            sink.setEffects(settings.videoSharpness, settings.videoSaturation, settings.videoContrast)
            sink.setFit(vulkanFitName())
            vulkanSink = sink
            vk.holder.addCallback(object : SurfaceHolder.Callback {
                // The surface's own size is what the compositor's swapchain must match; the window
                // can be wider than the visible panel when there is a cutout.
                override fun surfaceCreated(holder: SurfaceHolder) =
                    attachVulkanSurface(holder.surfaceFrame.width(), holder.surfaceFrame.height())

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                    attachVulkanSurface(width, height)

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    vulkanSink?.setSurface(null, 0, 0, refreshRate())
                }
            })
        } else {
            root.addView(surfaceView)
        }
        rootView = root
        // The panel's real size is only known once it is laid out, so fit is applied twice: now
        // with the display metrics, and again against the measured root for the exact edges.
        applyVideoFit()
        root.post { if (!exiting) applyVideoFit() }
        buildTouchPad()

        // Tiny centre-top session controls: the system bars, and how the frame lands on the panel.
        sessionMenuList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Skin.color("#EB0B121B"))
                setStroke(dp(1), Skin.color("#557BE33A"))
            }
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }
        sessionMenuOverlay = ScrollView(this).apply {
            isFillViewport = false
            visibility = View.GONE
            addView(sessionMenuList)
            layoutParams = FrameLayout.LayoutParams(
                dp(356),
                (resources.displayMetrics.heightPixels * 0.78f).toInt(),
                Gravity.TOP or Gravity.START,
            ).apply {
                topMargin = dp(40)
                leftMargin = dp(10)
            }
        }
        root.addView(sessionMenuOverlay)

        // Leaving is the one action that cannot be undone, so it asks first.
        confirmOverlay = FrameLayout(this).apply {
            setBackgroundColor(Skin.color("#EE04070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        sessionPill = TextView(this).apply {
            text = "\u25be"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Skin.color("#E2E8F0"))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Skin.color("#AA0B121B"))
                setStroke(dp(1), Skin.color("#334155"))
            }
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(dp(46), dp(26), Gravity.TOP or Gravity.START)
                .apply {
                    topMargin = dp(8)
                    leftMargin = dp(10)
                }
            setOnClickListener { toggleSessionMenu() }
        }
        root.addView(sessionPill)

        // Minimal rounded top-right telemetry pill
        hudView = TextView(this).apply {
            text = t("stream.native") + " • " + t("stream.connecting")
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Skin.color("#E2E8F0"))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Skin.color("#AA0B0F19"))
                setStroke(dp(1), Skin.color("#334155"))
            }
            setPadding(dp(10), dp(4), dp(10), dp(4))
            // Clear of the pad: RT and RB live in the top-right corner now.
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = dp(34) }
            isClickable = true
            setOnClickListener { setHudCollapsed(!hudCollapsed) }
        }
        hudView.visibility = if (hudVisible) View.VISIBLE else View.GONE
        root.addView(hudView)

        // Center dark-glass status / loading card
        statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Skin.color("#E6101624"))
                setStroke(dp(1), Skin.color("#334155"))
            }
            setPadding(dp(28), dp(22), dp(28), dp(22))
            layoutParams = FrameLayout.LayoutParams(
                minOf(dp(340), resources.displayMetrics.widthPixels - dp(48)),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
        }
        statusSpinner = ProgressBar(this).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                bottomMargin = dp(12)
            }
        }
        statusText = TextView(this).apply {
            text = t("stream.launching").format(titleName)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Skin.color("#F8FAFC"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        statusSubtext = TextView(this).apply {
            text = t("stream.cancel")
            textSize = 13f
            setTextColor(Skin.color("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        // The decoded format stays visible while a session starts, then the card steps aside.
        statusDetail = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Skin.color("#8B99AD"))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        statusCard.addView(statusSpinner)
        statusCard.addView(statusText)
        statusCard.addView(statusSubtext)
        statusCard.addView(statusDetail)
        root.addView(statusCard)

        // Polished dark-glass overlay menu (View + Menu chord or TV Back)
        menuOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Skin.color("#EE0F1522"))
                setStroke(dp(1), Skin.color("#334155"))
            }
            elevation = dp(14).toFloat()
            setPadding(dp(28), dp(22), dp(28), dp(20))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                dp(400),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
        }

        val menuTitle = TextView(this).apply {
            text = titleName
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Skin.color("#34D399"))
        }
        menuOverlay.addView(menuTitle)

        menuStatsView = TextView(this).apply {
            text = t("stream.overlayHint")
            textSize = 12f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setTextColor(Skin.color("#94A3B8"))
            setPadding(0, dp(4), 0, dp(16))
        }
        menuOverlay.addView(menuStatsView)

        menuOverlay.addView(makeMenuButton(t("stream.resume")) { toggleMenuOverlay() })
        menuOverlay.addView(makeMenuButton(t("stream.guide")) {
            toggleMenuOverlay()
            webrtcClient?.sendXboxGuideTap()
        })
        menuOverlay.addView(makeMenuButton(t("stream.quit"), destructive = true) {
            askToQuit()
        })

        root.addView(menuOverlay)
        root.addView(confirmOverlay)
        setContentView(root)
    }

    private fun toggleMenuOverlay() {
        val show = menuOverlay.visibility != View.VISIBLE
        menuOverlay.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            raiseChrome()
            menuOverlay.getChildAt(2)?.requestFocus()
        }
    }

    private fun updateStatus(msg: String, sub: String = "", showSpinner: Boolean = true) {
        if (msg.isBlank()) {
            statusCard.visibility = View.GONE
            if (::statusDetail.isInitialized) statusDetail.visibility = View.GONE
        } else {
            statusText.text = msg
            statusSubtext.text = sub
            statusSubtext.visibility = if (sub.isBlank()) View.GONE else View.VISIBLE
            statusSpinner.visibility = if (showSpinner) View.VISIBLE else View.GONE
            statusCard.visibility = View.VISIBLE
        }
    }

    private fun buildTouchPad() {
        if (::touchControls.isInitialized) runCatching { rootView.removeView(touchControls) }
        touchControls = TouchControlsView(
            this,
            layout = TouchPad.decode(settings.touchPadLayout).let { saved ->
                if (settings.touchPadLayout.isBlank()) {
                    TouchPad.preset(
                        runCatching { TouchPad.Preset.valueOf(settings.padPreset) }
                            .getOrDefault(TouchPad.Preset.XBOX),
                    )
                } else {
                    saved
                }
            },
            scalePercent = settings.touchPadScale,
            opacityPercent = settings.touchPadOpacity,
            editing = editingPad,
            doneLabel = t("stream.padDone"),
            resetLabel = t("stream.padReset"),
            onFrame = { frame ->
                inputHandler.setVirtualState(frame)
                logVirtualButtons(lastVirtualFrame, frame)
                lastVirtualFrame = frame
                // The pill doubles as the receipt: it shows what the pad just sent.
                val pressed = heldNames(frame)
                if (::sessionPill.isInitialized) sessionPill.text = pressed.ifEmpty { "\u25be" }
            },
            onHide = {
                touchControls.visibility = View.GONE
                inputHandler.clearVirtualState()
                Diagnostics.event("on-screen controls hidden from the pad")
            },
            onEdited = { layout ->
                settings.touchPadLayout = TouchPad.encode(layout)
                Diagnostics.event("on-screen pad layout saved")
            },
            snapToEdges = settings.padSnap,
            gridPercent = settings.padGrid,
            tint = settings.padTint,
            ornate = settings.padSkin == "RUNE",
            classic = settings.padSkin == "XBOX",
            finish = settings.padFinish,
            idleHideSeconds = if (settings.padShow == "AUTO") settings.padHideSeconds else 0,
            onGuide = { webrtcClient?.sendXboxGuideTap() },
            deadzone = settings.deadzone.coerceIn(0f, 0.35f),
            onDone = {
                editingPad = false
                val visible = touchControls.visibility == View.VISIBLE
                buildTouchPad()
                if (visible) touchControls.visibility = View.VISIBLE
            },
        )
        touchControls.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        rootView.addView(touchControls)
        applyPadVisibility()
    }

    /**
     * A pad on screen is in the way of someone holding a controller, so it only shows when there
     * is none — unless the person asked for it from the session menu, or is editing it.
     */
    private fun applyPadVisibility() {
        if (!::touchControls.isInitialized) return
        val wanted = settings.padShow != "OFF"
        val controller = padHideWithController() && connectedGamepad() != null
        touchControls.visibility = if (wanted && !controller) View.VISIBLE else View.GONE
    }

    private fun padHideWithController(): Boolean = settings.padHideWithGamepad && !editingPad

    /** The controller's name if one is plugged in or paired, so the menu can say which. */
    private fun connectedGamepad(): String? {
        val ids = InputDevice.getDeviceIds()
        for (id in ids) {
            val device = InputDevice.getDevice(id) ?: continue
            val sources = device.sources
            val pad = sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
                sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
            if (pad && !device.isVirtual) return device.name
        }
        return null
    }

    private val padListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = onPadsChanged()
        override fun onInputDeviceRemoved(deviceId: Int) = onPadsChanged()
        override fun onInputDeviceChanged(deviceId: Int) = onPadsChanged()
    }

    private fun onPadsChanged() {
        runOnUiThread {
            val name = connectedGamepad()
            Diagnostics.event("controller " + if (name == null) "disconnected" else "connected: $name")
            applyPadVisibility()
            if (::sessionMenuList.isInitialized) rebuildSessionMenu()
        }
    }

    private fun watchControllers() {
        val manager = getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return
        manager.registerInputDeviceListener(padListener, Handler(Looper.getMainLooper()))
    }

    /** The panel the person is looking at, if any, in the order they stack. */
    private fun visiblePanel(): ViewGroup? = when {
        ::confirmOverlay.isInitialized && confirmOverlay.visibility == View.VISIBLE -> confirmOverlay
        ::sessionMenuOverlay.isInitialized && sessionMenuOverlay.visibility == View.VISIBLE ->
            sessionMenuOverlay
        ::menuOverlay.isInitialized && menuOverlay.visibility == View.VISIBLE -> menuOverlay
        else -> null
    }

    private fun closePanel(panel: ViewGroup) {
        when (panel) {
            confirmOverlay -> dismissQuitPrompt()
            sessionMenuOverlay -> sessionMenuOverlay.visibility = View.GONE
            else -> toggleMenuOverlay()
        }
    }

    private fun focusFirstIn(group: ViewGroup?): Boolean {
        if (group == null) return false
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            if (child.isFocusable && child.requestFocus()) return true
            if (child is ViewGroup && focusFirstIn(child)) return true
        }
        return false
    }

    private fun collectFocusables(group: ViewGroup, out: MutableList<View> = mutableListOf()): List<View> {
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            if (child.isFocusable && child.isShown) out.add(child)
            if (child is ViewGroup) collectFocusables(child, out)
        }
        return out
    }

    private fun screenRect(view: View): Rect {
        val point = IntArray(2)
        view.getLocationOnScreen(point)
        return Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
    }

    /** The nearest control in [direction], so a D-pad never gets stuck on one cell. */
    private fun moveFocusIn(panel: ViewGroup, direction: Int) {
        val from = currentFocus
        if (from == null) {
            focusFirstIn(panel)
            return
        }
        val here = screenRect(from)
        val there = Rect()
        var best: View? = null
        var bestScore = Int.MAX_VALUE
        for (candidate in collectFocusables(panel)) {
            if (candidate === from || !candidate.isEnabled) continue
            there.set(screenRect(candidate))
            val along: Int
            val aside: Int
            when (direction) {
                View.FOCUS_UP -> {
                    if (there.bottom > here.top) continue
                    along = here.top - there.bottom
                    aside = kotlin.math.abs(there.centerX() - here.centerX())
                }
                View.FOCUS_DOWN -> {
                    if (there.top < here.bottom) continue
                    along = there.top - here.bottom
                    aside = kotlin.math.abs(there.centerX() - here.centerX())
                }
                View.FOCUS_LEFT -> {
                    if (there.right > here.left) continue
                    along = here.left - there.right
                    aside = kotlin.math.abs(there.centerY() - here.centerY())
                }
                else -> {
                    if (there.left < here.right) continue
                    along = there.left - here.right
                    aside = kotlin.math.abs(there.centerY() - here.centerY())
                }
            }
            val horizontal = direction == View.FOCUS_UP || direction == View.FOCUS_DOWN
            val overlap = if (horizontal) {
                minOf(here.right, there.right) - maxOf(here.left, there.left)
            } else {
                minOf(here.bottom, there.bottom) - maxOf(here.top, there.top)
            }
            val score = (if (overlap > 0) 0 else 10_000_000) + along * 100 + aside
            if (score < bestScore) {
                bestScore = score
                best = candidate
            }
        }
        val next = best ?: return
        if (!next.requestFocus(direction)) next.requestFocusFromTouch()
        next.requestRectangleOnScreen(Rect(0, 0, next.width, next.height), false)
    }

    /** Back to the GL renderer, with its window shown again, if the compositor cannot present. */
    private var fellBackToGl = false

    private fun fallBackToGlRenderer() {
        if (vulkanSink == null || fellBackToGl) return
        fellBackToGl = true
        Diagnostics.event("vulkan renderer unavailable, falling back to GL")
        vulkanView?.visibility = View.GONE
        surfaceView.visibility = View.VISIBLE
        // The saved preference is left alone: a driver that failed this once may still work when
        // the user tries again, and the next session deserves the same chance.
        webrtcClient?.attachStandardRenderer(fit == StreamFit.FILL)
        applyVideoFit()
        rebuildSessionMenu()
    }

    /**
     * Tears the compositor down before the EGL context it blits with: the sink's renderer holds
     * that context, and releasing it afterwards leaves a live object over freed memory.
     */
    private fun stopVideoSink() {
        val sink = vulkanSink ?: return
        vulkanSink = null
        runCatching { sink.release() }
    }

    /** Writes what the picture path is really doing, so the diagnostics can be trusted. */
    private fun startRendererDiagnostics() {
        scope.launch {
            while (!exiting) {
                delay(5000)
                val sink = vulkanSink
                Diagnostics.event(
                    when {
                        fellBackToGl -> "opengl es renderer presenting"
                        sink != null -> sink.summary()
                        else -> "opengl es renderer presenting"
                    },
                )
            }
        }
    }

    /** Hands the window's surface to the compositor once it exists and is laid out. */
    private fun attachVulkanSurface(width: Int, height: Int) {
        val view = vulkanView ?: return
        val surface = view.holder.surface
        if (surface == null || !surface.isValid) return
        // A surface that has not been measured yet would build a swapchain of the wrong size.
        if (width <= 0 || height <= 0) return
        Diagnostics.event("vulkan surface ${width}x$height")
        vulkanSink?.setSurface(surface, width, height, refreshRate())
        vulkanSink?.setFrameGeneration(com.openxcloud.video.VulkanVideoSink.FG_X2)
    }

    private fun refreshRate(): Float =
        runCatching { display?.refreshRate ?: 60f }.getOrDefault(60f)

    private fun vulkanFitName(): String = when (fit) {
        StreamFit.STRETCH -> "stretch"
        StreamFit.FILL -> "fill"
        else -> "fit"
    }

    private fun heldNames(frame: GamepadFrame): String {
        val names = mutableListOf<String>()
        if (frame.a) names.add("A")
        if (frame.b) names.add("B")
        if (frame.x) names.add("X")
        if (frame.y) names.add("Y")
        if (frame.leftTrigger > 0f) names.add("LT")
        if (frame.rightTrigger > 0f) names.add("RT")
        if (frame.leftShoulder) names.add("LB")
        if (frame.rightShoulder) names.add("RB")
        if (frame.leftThumb) names.add("LS")
        if (frame.rightThumb) names.add("RS")
        if (frame.dpadUp) names.add("▲")
        if (frame.dpadDown) names.add("▼")
        if (frame.dpadLeft) names.add("◀")
        if (frame.dpadRight) names.add("▶")
        if (frame.view) names.add("View")
        if (frame.menu) names.add("Menu")
        return names.joinToString(" ")
    }

    /** Records which on-screen buttons went down or up, so a report shows what the pad sent. */
    private fun logVirtualButtons(previous: GamepadFrame, current: GamepadFrame) {
        fun log(name: String, was: Boolean, now: Boolean) {
            if (was != now) Diagnostics.event("pad " + name + if (now) " down" else " up")
        }
        log("A", previous.a, current.a)
        log("B", previous.b, current.b)
        log("X", previous.x, current.x)
        log("Y", previous.y, current.y)
        log("LT", previous.leftTrigger > 0f, current.leftTrigger > 0f)
        log("RT", previous.rightTrigger > 0f, current.rightTrigger > 0f)
        log("LB", previous.leftShoulder, current.leftShoulder)
        log("RB", previous.rightShoulder, current.rightShoulder)
        log("L3", previous.leftThumb, current.leftThumb)
        log("R3", previous.rightThumb, current.rightThumb)
        log("D-up", previous.dpadUp, current.dpadUp)
        log("D-down", previous.dpadDown, current.dpadDown)
        log("D-left", previous.dpadLeft, current.dpadLeft)
        log("D-right", previous.dpadRight, current.dpadRight)
        log("View", previous.view, current.view)
        log("Menu", previous.menu, current.menu)
    }

    private fun toggleSessionMenu() {
        rebuildSessionMenu()
        val show = sessionMenuOverlay.visibility != View.VISIBLE
        sessionMenuOverlay.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            raiseChrome()
            sessionMenuOverlay.post { focusFirstIn(sessionMenuOverlay) }
        }
    }

    /**
     * The pad is added after the menus, so it would otherwise swallow every tap meant for them.
     * Whatever the person is looking at is brought back on top.
     */
    private fun raiseChrome() {
        if (::sessionMenuOverlay.isInitialized) sessionMenuOverlay.bringToFront()
        if (::menuOverlay.isInitialized) menuOverlay.bringToFront()
        if (::confirmOverlay.isInitialized) confirmOverlay.bringToFront()
        if (::sessionPill.isInitialized) sessionPill.bringToFront()
        if (::hudView.isInitialized) hudView.bringToFront()
    }

    private fun rebuildSessionMenu() {
        val keepTag = (currentFocus as? View)?.tag as? String
        nextSessionCellTag = 0
        sessionMenuList.removeAllViews()
        // The pad is edited from this menu while a game runs, so the menu must never fall behind it.
        if (::sessionMenuOverlay.isInitialized && sessionMenuOverlay.visibility == View.VISIBLE) {
            sessionMenuOverlay.bringToFront()
        }
        sessionMenuList.addView(menuHeader(t("stream.fit")))

        sessionMenuList.addView(buildFitRow())

        // On-Screen Controller: live theme switcher, 6 ergonomic presets, opacity & size chips
        val pad = connectedGamepad()
        sessionMenuList.addView(menuHeader(if (pad == null) t("stream.padSection") else t("stream.padSection") + "  ·  " + pad))

        // Controller Style (Xbox Controller / Generic Glass / Rune)
        sessionMenuList.addView(menuSubLabel(t("stream.padStyle")))
        sessionMenuList.addView(
            chipRow(
                listOf(
                    PadChip(t("stream.skinXboxFull"), settings.padSkin == "XBOX") {
                        settings.padSkin = "XBOX"
                        redrawPad()
                        rebuildSessionMenu()
                    },
                    PadChip(t("stream.skinGlassFull"), settings.padSkin == "GLASS") {
                        settings.padSkin = "GLASS"
                        redrawPad()
                        rebuildSessionMenu()
                    },
                    PadChip(t("stream.skinRune"), settings.padSkin == "RUNE") {
                        settings.padSkin = "RUNE"
                        redrawPad()
                        rebuildSessionMenu()
                    },
                ),
            ),
        )

        // 6 Ergonomic Layout Presets (3x2 grid) + live description
        val activePreset = runCatching { TouchPad.Preset.valueOf(settings.padPreset) }
            .getOrDefault(TouchPad.Preset.XBOX)
        sessionMenuList.addView(menuSubLabel(t("stream.padPresets")))
        TouchPad.quickPresets.chunked(3).forEach { rowPresets ->
            sessionMenuList.addView(
                chipRow(
                    rowPresets.map { preset ->
                        PadChip(t(preset.labelKey), activePreset == preset) {
                            settings.padPreset = preset.name
                            settings.touchPadLayout = ""
                            if (settings.padShow == "OFF") settings.padShow = "ALWAYS"
                            redrawPad()
                            rebuildSessionMenu()
                        }
                    },
                ),
            )
        }
        sessionMenuList.addView(
            TextView(this).apply {
                text = t(activePreset.descKey)
                textSize = 10.5f
                setTextColor(Skin.color("#8B99AD"))
                setPadding(dp(4), dp(2), dp(4), dp(6))
            },
        )

        // Opacity quick chips
        sessionMenuList.addView(menuSubLabel(t("stream.padOpacityShort")))
        sessionMenuList.addView(
            chipRow(
                listOf(40, 55, 75, 90, 100).map { pct ->
                    PadChip(pct.toString() + "%", settings.touchPadOpacity == pct) {
                        settings.touchPadOpacity = pct
                        redrawPad()
                        rebuildSessionMenu()
                    }
                },
            ),
        )

        // Size quick chips
        sessionMenuList.addView(menuSubLabel(t("stream.padSizeShort")))
        sessionMenuList.addView(
            chipRow(
                listOf(80, 90, 100, 110, 120).map { pct ->
                    PadChip(pct.toString() + "%", settings.touchPadScale == pct) {
                        settings.touchPadScale = pct
                        redrawPad()
                        rebuildSessionMenu()
                    }
                },
            ),
        )

        // Secondary pad actions (Show mode, Edit layout, With Controller, Accent tint)
        sessionMenuList.addView(
            iconGrid(
                listOf(
                    Triple(
                        R.drawable.ic_pad,
                        t("stream.padShow") + ": " + t(
                            when (settings.padShow) {
                                "AUTO" -> "stream.padShowAuto"
                                "OFF" -> "stream.padShowOff"
                                else -> "stream.padShowAlways"
                            },
                        ),
                        settings.padShow != "OFF",
                    ) to {
                        settings.padShow = when (settings.padShow) {
                            "ALWAYS" -> "AUTO"
                            "AUTO" -> "OFF"
                            else -> "ALWAYS"
                        }
                        redrawPad()
                        Diagnostics.event("on-screen controls: " + settings.padShow.lowercase())
                        rebuildSessionMenu()
                    },
                    Triple(R.drawable.ic_pad_edit, t("stream.padEdit"), editingPad) to {
                        editingPad = !editingPad
                        touchControls.visibility = View.VISIBLE
                        buildTouchPad()
                        touchControls.visibility = View.VISIBLE
                        rebuildSessionMenu()
                    },
                    Triple(
                        R.drawable.ic_pad,
                        t("stream.padGamepad") + ": " + t(
                            if (settings.padHideWithGamepad) "stream.padGamepadAuto"
                            else "stream.padGamepadAlways",
                        ),
                        !settings.padHideWithGamepad,
                    ) to {
                        settings.padHideWithGamepad = !settings.padHideWithGamepad
                        applyPadVisibility()
                        Diagnostics.event(
                            "on-screen controls with a controller: " +
                                if (settings.padHideWithGamepad) "hidden" else "shown",
                        )
                        rebuildSessionMenu()
                    },
                    Triple(R.drawable.ic_pad_tint, t("stream.padTint"), false) to {
                        settings.padTint = PadTints.next(settings.padTint)
                        redrawPad()
                        rebuildSessionMenu()
                    },
                ),
            ),
        )

        sessionMenuList.addView(menuHeader(t("stream.sessionSection")))
        sessionMenuList.addView(
            iconGrid(
                listOf(
                    Triple(R.drawable.ic_settings, t("stream.menuXbox"), false) to {
                        sessionMenuOverlay.visibility = View.GONE
                        webrtcClient?.sendXboxGuideTap()
                    },
                    Triple(R.drawable.ic_stats, t("stream.stats"), hudVisible) to {
                        hudVisible = !hudVisible
                        hudView.visibility = if (hudVisible) View.VISIBLE else View.GONE
                        Diagnostics.event("stats overlay " + if (hudVisible) "shown" else "hidden")
                        rebuildSessionMenu()
                    },
                    Triple(R.drawable.ic_info, t("stream.copyInfo"), false) to { copyScreenInfo() },
                    Triple(R.drawable.ic_exit, t("stream.exit"), false) to {
                        Diagnostics.event("quit from the session pill")
                        askToQuit()
                    },
                ),
            ),
        )
        if (!keepTag.isNullOrBlank() && sessionMenuOverlay.visibility == View.VISIBLE) {
            sessionMenuList.post {
                sessionMenuList.findViewWithTag<View>(keepTag)?.let { view ->
                    view.requestFocus()
                    view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), false)
                }
            }
        }
    }

    /** Stable tag base so rebuilding the session panel returns focus to the option just used. */
    private var nextSessionCellTag = 0

    /** Rebuilds the pad on the spot, keeping it visible if it already was. */
    private fun redrawPad() {
        buildTouchPad()
        if (::sessionMenuOverlay.isInitialized && sessionMenuOverlay.visibility == View.VISIBLE) {
            sessionMenuOverlay.bringToFront()
        }
    }

    private fun menuHeader(text: String): TextView = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 9.5f
        letterSpacing = 0.14f
        setTextColor(Skin.color("#7BE33A"))
        setPadding(dp(4), dp(7), dp(4), dp(4))
    }

    private fun menuSubLabel(text: String): TextView = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 8.5f
        letterSpacing = 0.12f
        setTextColor(Skin.color("#7C8FA6"))
        setPadding(dp(4), dp(5), dp(4), dp(3))
    }

    private data class PadChip(val label: String, val active: Boolean, val onClick: () -> Unit)

    private fun chipRow(items: List<PadChip>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(3))
            items.forEachIndexed { idx, (caption, active, action) ->
                addView(
                    TextView(this@StreamActivity).apply {
                        text = caption
                        textSize = 10.5f
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        gravity = Gravity.CENTER
                        typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
                        setTextColor(Skin.color(if (active) "#0B121B" else "#D8E2EE"))
                        background = chipDrawable(active, focused = false)
                        setPadding(dp(6), dp(7), dp(6), dp(7))
                        isClickable = true
                        isFocusable = true
                        defaultFocusHighlightEnabled = false
                        tag = "session:" + (nextSessionCellTag++)
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        ).apply {
                            if (idx > 0) leftMargin = dp(5)
                        }
                        setOnFocusChangeListener { v, hasFocus ->
                            v.background = chipDrawable(active, focused = hasFocus)
                        }
                        setOnClickListener { action() }
                    },
                )
            }
        }

    private fun chipDrawable(active: Boolean, focused: Boolean): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(
                Skin.color(
                    when {
                        active -> "#7BE33A"
                        focused -> "#1C3222"
                        else -> "#151D2C"
                    },
                ),
            )
            setStroke(
                dp(if (focused || active) 2 else 1),
                Skin.color(if (focused || active) "#7BE33A" else "#2E3B4E"),
            )
        }

    /** Four across, icon over caption: the menu stays short even with every option in it. */
    private fun iconGrid(entries: List<Pair<Triple<Int, String, Boolean>, () -> Unit>>): LinearLayout {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        entries.chunked(4).forEach { row ->
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            row.forEach { (spec, action) ->
                line.addView(iconCell(spec.first, spec.second, spec.third, action))
            }
            while (line.childCount < 4) {
                line.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                })
            }
            column.addView(line)
        }
        return column
    }

    private fun iconCell(icon: Int, caption: String, active: Boolean, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            tag = "session:${nextSessionCellTag++}"
            setPadding(dp(2), dp(4), dp(2), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(
                ImageView(this@StreamActivity).apply {
                    setImageResource(icon)
                    contentDescription = caption
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        Skin.color(if (active) "#7BE33A" else "#C6D0DC"),
                    )
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(Skin.color(if (active) "#14261A" else "#1A2233"))
                        setStroke(
                            dp(if (active) 2 else 1),
                            Skin.color(if (active) "#7BE33A" else "#334155"),
                        )
                    }
                    setPadding(dp(9), dp(9), dp(9), dp(9))
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                },
            )
            addView(
                TextView(this@StreamActivity).apply {
                    text = caption
                    textSize = 8.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setTextColor(Skin.color(if (active) "#7BE33A" else "#8B99AD"))
                    setPadding(0, dp(3), 0, 0)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                },
            )
            isFocusable = true
            defaultFocusHighlightEnabled = false
            setOnFocusChangeListener { v, hasFocus ->
                v.background = if (hasFocus) {
                    GradientDrawable().apply {
                        cornerRadius = dp(Skin.corner(10)).toFloat()
                        setColor(Skin.color("#14261A"))
                        setStroke(dp(2), Skin.color("#7BE33A"))
                    }
                } else {
                    null
                }
            }
            setOnClickListener { onClick() }
        }

    private fun buildFitRow(): LinearLayout {
        val icons = mapOf(
            StreamFit.FIT to R.drawable.ic_fit,
            StreamFit.STRETCH to R.drawable.ic_stretch,
            StreamFit.FILL to R.drawable.ic_fill,
            StreamFit.MAX to R.drawable.ic_nomargins,
        )
        val labels = mapOf(
            StreamFit.FIT to t("settings.fit"),
            StreamFit.STRETCH to t("settings.stretch"),
            StreamFit.FILL to t("settings.fill"),
            StreamFit.MAX to t("settings.none"),
        )
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(6))
            for ((mode, iconRes) in icons) {
                addView(
                    ImageView(this@StreamActivity).apply {
                        setImageResource(iconRes)
                        tag = "fit:${mode.name}"
                        contentDescription = labels[mode]
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        val selected = fit == mode
                        imageTintList = android.content.res.ColorStateList.valueOf(
                            Skin.color(if (selected) "#7BE33A" else "#94A3B8"),
                        )
                        background = GradientDrawable().apply {
                            cornerRadius = dp(10).toFloat()
                            setColor(Skin.color(if (selected) "#14261A" else "#1A2233"))
                            setStroke(
                                dp(if (selected) 2 else 1),
                                Skin.color(if (selected) "#7BE33A" else "#334155"),
                            )
                        }
                        setPadding(dp(9), dp(9), dp(9), dp(9))
                        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                            leftMargin = dp(4)
                            rightMargin = dp(4)
                        }
                        isClickable = true
                        isFocusable = true
                        defaultFocusHighlightEnabled = false
                        setOnFocusChangeListener { v, hasFocus ->
                            if (hasFocus) {
                                v.scaleX = 1f
                                v.background = GradientDrawable().apply {
                                    cornerRadius = dp(10).toFloat()
                                    setColor(Skin.color("#14261A"))
                                    setStroke(dp(2), Skin.color("#7BE33A"))
                                }
                            } else {
                                v.background = GradientDrawable().apply {
                                    cornerRadius = dp(10).toFloat()
                                    setColor(Skin.color(if (fit == mode) "#14261A" else "#1A2233"))
                                    setStroke(
                                        dp(if (fit == mode) 2 else 1),
                                        Skin.color(if (fit == mode) "#7BE33A" else "#334155"),
                                    )
                                }
                            }
                        }
                        setOnClickListener {
                            fit = mode
                            applyVideoFit()
                            rebuildSessionMenu()
                        }
                    },
                )
            }
        }
    }

    private fun sessionOption(label: String, active: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = if (active) "\u2713  $label" else "     $label"
            textSize = 13f
            setTextColor(Skin.color(if (active) "#7BE33A" else "#C6D0DC"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            isClickable = true
            isFocusable = true
            defaultFocusHighlightEnabled = false
            setOnFocusChangeListener { v, hasFocus ->
                v.background = if (hasFocus) {
                    GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setStroke(dp(2), Skin.color("#7BE33A"))
                    }
                } else {
                    null
                }
            }
            setOnClickListener { onClick() }
        }

    /**
     * Fit gives the renderer exactly the 16:9 box it is streaming, so the video is whole and the
     * bars sit outside it; fill gives it the panel and lets the scaler crop to it. Both change the
     * surface's real size, which is what a SurfaceView needs to re-layout.
     */
    private fun applyVideoFit() {
        val metrics = resources.displayMetrics
        // The window is not always as wide as the display reports: a side cutout can leave the
        // metrics narrower than the view the app is laid out in. The measured root wins once it
        // exists, so the picture is placed against the pixels that are actually on screen.
        val laidOut = ::rootView.isInitialized && rootView.width > 0 && rootView.height > 0
        val screenWidth = if (laidOut) rootView.width else metrics.widthPixels
        val screenHeight = if (laidOut) rootView.height else metrics.heightPixels
        val (fittedWidth, fittedHeight) = ScreenFit.fitted(screenWidth, screenHeight)
        surfaceView.layoutParams = when (fit) {
            // Pinned to the visible panel rather than MATCH_PARENT: with a cutout the window can be
            // wider than the pixels the user can actually see, and the picture would run off-screen.
            StreamFit.MAX -> FrameLayout.LayoutParams(screenWidth, screenHeight, Gravity.TOP or Gravity.START)
            StreamFit.FILL -> FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            )
            else -> FrameLayout.LayoutParams(fittedWidth, fittedHeight, Gravity.CENTER)
        }
        runCatching { surfaceView.requestLayout() }
        vulkanSink?.setFit(vulkanFitName())
        runCatching { webrtcClient?.setScalingType(fill = fit == StreamFit.FILL) }
            .onFailure { Diagnostics.event("scaling failed: ${it.message}") }
        // The window stays inside the visible panel: claiming the cutout is what pushed the picture
        // past the edge of the physical screen on a 2688 px panel reported as 2558 px to the app.
        window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        // Stretch keeps the frame whole and pulls it to the panel's edges. From Android 10 a
        // SurfaceView is composed in the view hierarchy, so a view transform scales its surface.
        // Stretch and No margins both pull the whole frame to the panel's edges; the latter renders
        // into a full-panel surface first, so its box is the panel itself.
        val stretchX = when (fit) {
            StreamFit.STRETCH, StreamFit.MAX -> screenWidth.toFloat() / fittedWidth
            else -> 1f
        }
        val stretchY = when (fit) {
            StreamFit.STRETCH, StreamFit.MAX -> screenHeight.toFloat() / fittedHeight
            else -> 1f
        }
        runCatching {
            surfaceView.scaleX = stretchX
            surfaceView.scaleY = stretchY
        }
        Diagnostics.event(
            "video fit ${fit.name}: surface " + when (fit) {
                StreamFit.FILL, StreamFit.MAX -> "${screenWidth}x${screenHeight}"
                else -> "${fittedWidth}x${fittedHeight}"
            } + if (fit == StreamFit.STRETCH) " x${"%.2f".format(stretchX)}" else "",
        )
    }

    /** Tap the pill to fold it into a small marker; tap the marker to bring the numbers back. */
    private fun setHudCollapsed(collapsed: Boolean) {
        hudCollapsed = collapsed
        hudView.text = if (collapsed) "\u25a4" else hudLine.ifBlank { t("stream.native") + " • " + t("stream.connecting") }
        hudView.textSize = if (collapsed) 14f else 11.5f
        hudView.setPadding(
            dp(if (collapsed) 8 else 10),
            dp(if (collapsed) 5 else 4),
            dp(if (collapsed) 8 else 10),
            dp(if (collapsed) 5 else 4),
        )
        Diagnostics.event("stats overlay " + if (collapsed) "collapsed" else "expanded")
    }

    private fun renderHud(s: StreamStats) {
        lastFrameWidth = s.width
        lastFrameHeight = s.height
        val llTag = if (s.lowLatencyActive) "LL:ON" else "LL:OFF"
        val decShort = s.decoderName.ifBlank { "hw" }.take(22)
        val codec = webrtcClient?.videoCodec?.takeIf { it.isNotBlank() }
        var line = String.format(
            Locale.US,
            "%s%s (%s) | %dx%d | DT %.1fms | JB %.1fms | FPS %.0f | PING %.0fms | %.1fM | FL %.1f%%",
            if (codec == null) "" else "$codec  ",
            decShort,
            llTag,
            s.width,
            s.height,
            s.decodeTimeMs,
            s.jitterBufMs,
            s.fps,
            s.pingMs,
            s.bitrateMbps,
            s.rollingDropPct,
        )
        val vulkan = vulkanSink
        val vulkanLine = if (vulkan != null && vulkan.isPresenting()) {
            val stats = vulkan.stats()
            val presented = stats?.getOrNull(3) ?: 0f
            " | VULKAN x2 FG @ ${presented.toInt()}fps"
        } else if (vulkan != null && vulkan.isActive()) {
            // A compositor with no presented frame is not a working renderer, and the HUD must not
            // pretend otherwise.
            " | VULKAN no output"
        } else {
            " | OPENGL"
        }
        line = line + vulkanLine
        hudLine = line
        if (hudVisible && !hudCollapsed) hudView.text = line
        val path = when {
            vulkanSink?.isPresenting() == true -> {
                val presented = vulkanSink?.stats()?.getOrNull(3) ?: 0f
                "VULKAN x2 FG @ ${presented.toInt()}fps"
            }
            else -> "OPENGL"
        }
        menuStatsView.text = String.format(
            Locale.US,
            "%s • DT %.1fms • JB %.1fms • %.0f FPS • PING %.0fms",
            path,
            s.decodeTimeMs,
            s.jitterBufMs,
            s.fps,
            s.pingMs,
        )
    }

    private fun makeMenuButton(label: String, destructive: Boolean = false, onClick: () -> Unit): Button {
        val normalBg = if (destructive) "#24161B" else "#1A2233"
        val focusBg = if (destructive) "#7F1D1D" else "#14532D"
        val focusStroke = if (destructive) "#F87171" else "#34D399"
        val normalStroke = if (destructive) "#4C1D24" else "#334155"

        fun bg(focused: Boolean) = GradientDrawable().apply {
            cornerRadius = dp(Skin.corner(12)).toFloat()
            setColor(Skin.color(if (focused) focusBg else normalBg))
            setStroke(dp(if (focused) 2 else 1), Skin.color(if (focused) focusStroke else normalStroke))
        }

        return Button(this).apply {
            text = label
            isAllCaps = false
            stateListAnimator = null
            isFocusable = true
            isFocusableInTouchMode = true
            defaultFocusHighlightEnabled = false
            textSize = 14.5f
            setTextColor(Skin.color(if (destructive) "#FCA5A5" else "#F8FAFC"))
            background = bg(false)
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(9) }
            setOnFocusChangeListener { v, hasFocus -> v.background = bg(hasFocus) }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
