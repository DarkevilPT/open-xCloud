package com.openxcloud.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.openxcloud.R
import com.openxcloud.api.CloudTitle
import com.openxcloud.api.XCloudApiClient
import com.openxcloud.auth.AuthRepository
import com.openxcloud.auth.DeviceCodeResponse
import com.openxcloud.auth.XCloudSessionAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The library: every game on Xbox Cloud Gaming, browsable before signing in, with the account,
 * settings and stream entry points on top. Signing in only adds the titles you recently played.
 */
class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var authRepo: AuthRepository
    private lateinit var favoritesStore: FavoritesStore
    private lateinit var settings: SettingsStore
    private val api = XCloudApiClient()

    private var sessionAuth: XCloudSessionAuth? = null
    private var allTitles: List<CloudTitle> = emptyList()
    private var recentTitles: List<CloudTitle> = emptyList()
    private var favoriteIds: Set<String> = emptySet()
    private var filterMode: LibraryFilterMode = LibraryFilterMode.ALL
    private var searchQuery: String = ""
    private var authJob: Job? = null
    private var catalogJob: Job? = null
    private var pendingDeviceCode: DeviceCodeResponse? = null

    private lateinit var content: LinearLayout
    private lateinit var headerStatus: TextView
    private lateinit var profileBtn: Button
    private lateinit var searchRow: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var clearSearchBtn: Button
    private lateinit var filterModeBtn: Button
    private lateinit var sectionTitle: TextView
    private lateinit var grid: RecyclerView
    private lateinit var emptyState: LinearLayout
    private lateinit var footerHint: TextView

    private lateinit var signInOverlay: FrameLayout
    private lateinit var authCodeText: TextView
    private lateinit var authHintText: TextView
    private lateinit var authStatusText: TextView
    private lateinit var authRetryBtn: Button

    private lateinit var settingsOverlay: FrameLayout

    private val titleAdapter = TitleAdapter(
        onSelect = { title -> onTitleSelected(title) },
        onToggleFavorite = { title -> toggleFavorite(title) },
    )

    private fun t(key: String): String = Strings.of(settings.language)(key)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authRepo = AuthRepository(this)
        favoritesStore = FavoritesStore(this)
        settings = SettingsStore(this)
        favoriteIds = favoritesStore.getAll()
        buildUi()
        loadCatalogue()
        silentSignIn()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (grid.layoutManager as? GridLayoutManager)?.spanCount = gridSpanCount()
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#060A10"))
        }

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setPadding(edge(), dp(10), edge(), dp(8))
        }
        root.addView(content)

        // Header: logo, wordmark, status, settings and account
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        header.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_logo)
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            },
        )
        val wordmark = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }
        wordmark.addView(
            TextView(this).apply {
                text = "open-xCloud"
                textSize = 21f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#F1F5F9"))
            },
        )
        headerStatus = TextView(this).apply {
            text = t("status.loading")
            textSize = 12f
            setTextColor(Color.parseColor("#7C8BA1"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        wordmark.addView(headerStatus)
        header.addView(wordmark)

        profileBtn = makePill(t("signin")) { onAccountTapped() }
        header.addView(
            makePill("⚙") { toggleSettings(true) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { rightMargin = dp(8) }
            },
        )
        header.addView(profileBtn)
        content.addView(header)

        // Search + filters
        searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
        }
        searchInput = EditText(this).apply {
            hint = t("search.hint")
            setHintTextColor(Color.parseColor("#5C6B80"))
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 14f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = cardBackground(focused = false, fill = "#101722")
            setPadding(dp(18), dp(11), dp(18), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnFocusChangeListener { v, hasFocus ->
                v.background = cardBackground(focused = hasFocus, fill = "#101722")
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    clearSearchBtn.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                    applyFilter()
                }
            })
        }
        searchRow.addView(searchInput)
        clearSearchBtn = makePill("✕") {
            searchInput.setText("")
            searchInput.requestFocus()
        }.apply { visibility = View.GONE }
        searchRow.addView(clearSearchBtn)
        filterModeBtn = makePill(filterLabel()) {
            filterMode = filterMode.next()
            filterModeBtn.text = filterLabel()
            applyFilter()
        }
        searchRow.addView(filterModeBtn)
        content.addView(searchRow)

        sectionTitle = TextView(this).apply {
            text = ""
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#9BA8BC"))
            setPadding(dp(4), dp(6), 0, dp(6))
            visibility = View.GONE
        }
        content.addView(sectionTitle)

        // Library grid
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, gridSpanCount())
            adapter = titleAdapter
            itemAnimator = null
            clipToPadding = false
            setPadding(0, 0, 0, dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            visibility = View.GONE
        }
        content.addView(grid)

        emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = t("guest.title")
                    textSize = 20f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#F1F5F9"))
                    gravity = Gravity.CENTER
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = t("guest.body")
                    textSize = 14f
                    setTextColor(Color.parseColor("#8B99AD"))
                    gravity = Gravity.CENTER
                    setPadding(dp(24), dp(10), dp(24), dp(8))
                },
            )
            addView(
                makePill(t("retry")) { loadCatalogue() }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(8) }
                },
            )
        }
        content.addView(emptyState)

        footerHint = TextView(this).apply {
            text = "A: play  ·  hold: favourite  ·  View + Menu in game: overlay"
            textSize = 11f
            setTextColor(Color.parseColor("#57647A"))
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        content.addView(footerHint)

        root.addView(buildSignInOverlay())
        root.addView(buildSettingsOverlay())
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            content.setPadding(edge() + bars.left, dp(10) + bars.top, edge() + bars.right, dp(8) + bars.bottom)
            insets
        }
    }

    private fun buildSignInOverlay(): FrameLayout {
        signInOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#EE04070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(24), dp(10), dp(24))
        }
        val cardWidth = minOf(resources.displayMetrics.widthPixels - 2 * edge() - dp(10), dp(520))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = cardBackground(focused = false, fill = "#0C121B", strokeColor = "#1F7A3A")
            setPadding(dp(22), dp(22), dp(22), dp(22))
            layoutParams = LinearLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        card.addView(
            TextView(this).apply {
                text = t("signin.code")
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#F1F5F9"))
                gravity = Gravity.CENTER
            },
        )
        authHintText = TextView(this).apply {
            text = "${t("signin.step1")}  ·  ${t("signin.step2")}  ·  ${t("signin.step3")}"
            textSize = 13f
            setTextColor(Color.parseColor("#8B99AD"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        card.addView(authHintText)
        authCodeText = TextView(this).apply {
            text = "········"
            textSize = 40f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#7BE33A"))
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(6))
            setTextIsSelectable(true)
        }
        card.addView(authCodeText)
        authStatusText = TextView(this).apply {
            text = ""
            textSize = 12f
            setTextColor(Color.parseColor("#8B99AD"))
            gravity = Gravity.CENTER
        }
        card.addView(authStatusText)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        buttons.addView(makePill(t("signin.open")) { openLoginPage() })
        buttons.addView(makePill(t("signin.copy")) { copyCode() })
        authRetryBtn = makePill(t("signin.newcode")) { startSignIn() }.apply { visibility = View.GONE }
        buttons.addView(authRetryBtn)
        card.addView(buttons)
        card.addView(
            makePill(t("back")) { signInOverlay.visibility = View.GONE }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) }
            },
        )

        column.addView(card)
        scroll.addView(column)
        signInOverlay.addView(scroll)
        return signInOverlay
    }

    private fun buildSettingsOverlay(): FrameLayout {
        settingsOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#EE04070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        return settingsOverlay
    }

    private fun toggleSettings(open: Boolean) {
        if (open) {
            settingsOverlay.removeAllViews()
            settingsOverlay.addView(buildSettingsOverlayContent())
        }
        settingsOverlay.visibility = if (open) View.VISIBLE else View.GONE
    }

    private fun buildSettingsOverlayContent(): View {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(edge() + dp(4), dp(20), edge() + dp(4), dp(24))
        }
        column.addView(
            TextView(this).apply {
                text = t("settings")
                textSize = 22f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#F1F5F9"))
                setPadding(dp(4), 0, 0, dp(6))
            },
        )
        column.addView(sectionHeader(t("settings.stream")))
        column.addView(
            settingsRow(t("settings.quality"), settings.quality.label) {
                settings.quality = StreamQuality.entries[(settings.quality.ordinal + 1) % StreamQuality.entries.size]
                toggleSettings(true)
            },
        )
        column.addView(
            settingsRow(t("settings.region"), regionLabel()) {
                cycleRegion()
                toggleSettings(true)
            },
        )
        column.addView(
            settingsToggle(t("settings.hud"), settings.hudEnabled) {
                settings.hudEnabled = it
                toggleSettings(true)
            },
        )
        column.addView(
            settingsToggle(t("settings.rumble"), settings.rumbleEnabled) {
                settings.rumbleEnabled = it
                toggleSettings(true)
            },
        )
        column.addView(
            settingsRow(t("settings.deadzone"), String.format("%.2f", settings.deadzone)) {
                val options = listOf(0.04f, 0.06f, 0.10f, 0.14f)
                val index = options.indexOfFirst { it == settings.deadzone }.coerceAtLeast(0)
                settings.deadzone = options[(index + 1) % options.size]
                toggleSettings(true)
            },
        )
        column.addView(sectionHeader(t("settings.app")))
        column.addView(
            settingsRow(t("settings.language"), settings.language.label) {
                settings.language = AppLanguage.entries[(settings.language.ordinal + 1) % AppLanguage.entries.size]
                recreate()
            },
        )
        column.addView(
            settingsRow(t("settings.market"), marketLabel()) {
                val options = listOf("auto", "US", "GB", "PT", "BR", "ES", "FR", "DE")
                val index = options.indexOfFirst { it == settings.market }.coerceAtLeast(0)
                settings.market = options[(index + 1) % options.size]
                loadCatalogue()
                toggleSettings(true)
            },
        )
        column.addView(sectionHeader(t("settings.account")))
        column.addView(
            settingsRow(
                t("settings.account"),
                if (sessionAuth != null) t("signout") else t("settings.notsigned"),
            ) {
                if (sessionAuth != null) {
                    authRepo.clearAuth()
                    sessionAuth = null
                    recentTitles = emptyList()
                    updateAccountButton()
                    toggleSettings(false)
                    applyFilter()
                } else {
                    toggleSettings(false)
                    startSignIn()
                }
            },
        )
        column.addView(
            TextView(this).apply {
                text = t("settings.about")
                textSize = 11f
                setTextColor(Color.parseColor("#57647A"))
                setPadding(dp(4), dp(18), dp(4), dp(8))
            },
        )
        column.addView(
            makePill(t("settings.close")) { toggleSettings(false) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            },
        )
        scroll.addView(column)
        return scroll
    }

    private fun sectionHeader(label: String): TextView = TextView(this).apply {
        text = label.uppercase()
        textSize = 11f
        letterSpacing = 0.12f
        setTextColor(Color.parseColor("#5F7188"))
        setPadding(dp(4), dp(16), 0, dp(6))
    }

    private fun settingsRow(label: String, value: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBackground(focused = false, fill = "#0D141D")
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
            addView(
                TextView(this@MainActivity).apply {
                    text = label
                    textSize = 15f
                    setTextColor(Color.parseColor("#E6ECF5"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = value
                    textSize = 13f
                    setTextColor(Color.parseColor("#7BE33A"))
                },
            )
            setOnClickListener { onClick() }
        }

    private fun settingsToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBackground(focused = false, fill = "#0D141D")
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
            addView(
                TextView(this@MainActivity).apply {
                    text = label
                    textSize = 15f
                    setTextColor(Color.parseColor("#E6ECF5"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = if (checked) "ON" else "OFF"
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (checked) Color.parseColor("#7BE33A") else Color.parseColor("#5F7188"))
                },
            )
            setOnClickListener { onChange(!checked) }
        }

    // ---------------------------------------------------------------- catalogue

    private fun loadCatalogue() {
        catalogJob?.cancel()
        catalogJob = scope.launch {
            if (allTitles.isEmpty()) {
                emptyState.visibility = View.GONE
                grid.visibility = View.GONE
                headerStatus.text = t("loading")
            }
            try {
                val titles = api.fetchPublicCatalog(
                    market = settings.resolvedMarket(),
                    language = settings.resolvedLanguageTag(),
                ) { partial ->
                    runOnUiThread {
                        allTitles = partial
                        showLibrary()
                    }
                }
                allTitles = titles
                showLibrary()
            } catch (e: Exception) {
                headerStatus.text = e.message ?: "Could not load the catalogue"
                if (allTitles.isEmpty()) {
                    emptyState.visibility = View.VISIBLE
                    grid.visibility = View.GONE
                    searchRow.visibility = View.GONE
                    sectionTitle.visibility = View.GONE
                }
            }
        }
    }

    private fun showLibrary() {
        emptyState.visibility = View.GONE
        grid.visibility = View.VISIBLE
        searchRow.visibility = View.VISIBLE
        footerHint.visibility = View.VISIBLE
        sectionTitle.visibility = View.VISIBLE
        applyFilter()
    }

    private fun applyFilter() {
        val merged = recentTitles + allTitles.filter { candidate ->
            recentTitles.none { it.productId == candidate.productId }
        }
        val filtered = TitleLibraryFilter.filterAndSort(
            titles = merged,
            favoriteProductIds = favoriteIds,
            mode = filterMode,
            query = searchQuery,
        )
        titleAdapter.submit(filtered, favoriteIds, settings.quality == StreamQuality.FULL_HD)
        sectionTitle.text = "${t("library.all")}  ·  ${t("library.count").format(filtered.size)}"
        headerStatus.text = if (sessionAuth == null) {
            t("status.notsigned") + "  ·  " + t("library.count").format(allTitles.size)
        } else {
            "✓ " + (sessionAuth?.regions?.firstOrNull { it.baseUri == sessionAuth?.host }?.name
                ?: "Connected") + "  ·  " + t("library.count").format(allTitles.size)
        }
    }

    private fun filterLabel(): String = when (filterMode) {
        LibraryFilterMode.ALL -> "☰"
        LibraryFilterMode.FAVORITES -> "♥"
        LibraryFilterMode.RECENT -> "★"
    }

    private fun onTitleSelected(title: CloudTitle) {
        if (sessionAuth == null) {
            startSignIn()
            return
        }
        launchGame(title)
    }

    private fun launchGame(title: CloudTitle) {
        val auth = sessionAuth ?: return
        val quality = settings.quality
        val intent = Intent(this, StreamActivity::class.java).apply {
            putExtra(StreamActivity.EXTRA_HOST, auth.host)
            putExtra(StreamActivity.EXTRA_GS_TOKEN, auth.gsToken)
            putExtra(StreamActivity.EXTRA_TITLE_ID, title.titleId)
            putExtra(StreamActivity.EXTRA_TITLE_NAME, title.name)
            putExtra(StreamActivity.EXTRA_WIDTH, quality.width)
            putExtra(StreamActivity.EXTRA_HEIGHT, quality.height)
            putExtra(StreamActivity.EXTRA_BITRATE_KBPS, quality.bitrateKbps)
            putExtra(StreamActivity.EXTRA_HUD, settings.hudEnabled)
            putExtra(StreamActivity.EXTRA_RUMBLE, settings.rumbleEnabled)
            putExtra(StreamActivity.EXTRA_DEADZONE, settings.deadzone)
        }
        startActivity(intent)
    }

    private fun toggleFavorite(title: CloudTitle) {
        favoriteIds = favoritesStore.toggle(title.productId)
        applyFilter()
    }

    // ---------------------------------------------------------------- account

    private fun onAccountTapped() {
        if (sessionAuth != null) {
            toggleSettings(true)
        } else {
            startSignIn()
        }
    }

    private fun updateAccountButton() {
        profileBtn.text = if (sessionAuth != null) {
            sessionAuth?.regions?.firstOrNull { it.baseUri == sessionAuth?.host }?.name?.take(10)
                ?: t("signout")
        } else {
            t("signin")
        }
    }

    private fun silentSignIn() {
        if (!authRepo.hasSavedRefreshToken()) return
        authJob?.cancel()
        authJob = scope.launch {
            headerStatus.text = t("status.silent")
            try {
                val auth = authRepo.refreshAndLogin()
                onAuthenticated(auth)
            } catch (e: Exception) {
                headerStatus.text = t("status.notsigned")
            }
        }
    }

    private fun startSignIn() {
        authJob?.cancel()
        signInOverlay.visibility = View.VISIBLE
        authCodeText.text = "········"
        authStatusText.text = t("signin.contacting")
        authRetryBtn.visibility = View.GONE
        authJob = scope.launch {
            try {
                val dc = authRepo.startDeviceCodeAuth()
                pendingDeviceCode = dc
                authCodeText.text = dc.userCode
                authStatusText.text = t("signin.waiting")
                val auth = authRepo.pollDeviceCodeAndLogin(dc)
                authStatusText.text = t("signin.approved")
                signInOverlay.visibility = View.GONE
                onAuthenticated(auth)
            } catch (e: Exception) {
                authStatusText.text = "${t("signin.failed")}\n${e.message.orEmpty()}"
                authRetryBtn.visibility = View.VISIBLE
                pendingDeviceCode = null
            }
        }
    }

    private suspend fun onAuthenticated(auth: XCloudSessionAuth) {
        sessionAuth = auth
        updateAccountButton()
        headerStatus.text = t("status.loading")
        runCatching { api.fetchRecentTitles(auth.host, auth.gsToken) }
            .onSuccess { recentTitles = it }
        if (allTitles.isEmpty()) loadCatalogue() else applyFilter()
    }

    private fun openLoginPage() {
        val uri = pendingDeviceCode?.verificationUri?.takeIf { it.isNotBlank() }
            ?: "https://www.microsoft.com/link"
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
            .onFailure { Toast.makeText(this, "No browser could open $uri", Toast.LENGTH_SHORT).show() }
    }

    private fun copyCode() {
        val code = pendingDeviceCode?.userCode ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Xbox sign-in code", code))
        Toast.makeText(this, t("signin.copied"), Toast.LENGTH_SHORT).show()
    }

    private fun cycleRegion() {
        val auth = sessionAuth ?: return
        if (auth.regions.isEmpty()) return
        val current = auth.regions.indexOfFirst { it.baseUri == auth.host }
        val next = auth.regions[(current + 1) % auth.regions.size]
        settings.regionHost = next.baseUri
        authRepo.setPreferredRegionHost(next.baseUri)
        sessionAuth = auth.copy(host = next.baseUri)
        updateAccountButton()
    }

    private fun regionLabel(): String = sessionAuth?.regions
        ?.firstOrNull { it.baseUri == sessionAuth?.host }?.name
        ?: t("settings.region.auto")

    private fun marketLabel(): String = if (settings.market == "auto") {
        t("settings.region.auto") + " (" + settings.resolvedMarket() + ")"
    } else {
        settings.market
    }

    // ---------------------------------------------------------------- drawing helpers

    private fun makePill(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        minWidth = 0
        minHeight = 0
        setTextColor(Color.parseColor("#E9EFF7"))
        background = cardBackground(focused = false, fill = "#111A26")
        setPadding(dp(14), dp(9), dp(14), dp(9))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = dp(6) }
        setOnFocusChangeListener { v, hasFocus ->
            v.background = cardBackground(focused = hasFocus, fill = "#111A26")
        }
        setOnClickListener { onClick() }
    }

    private fun cardBackground(
        focused: Boolean,
        fill: String = "#0F151F",
        strokeColor: String = "#1B2431",
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat()
        setColor(Color.parseColor(if (focused) "#14261A" else fill))
        setStroke(dp(if (focused) 2 else 1), Color.parseColor(if (focused) "#7BE33A" else strokeColor))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun edge(): Int {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        return if (widthDp < 600) dp(12) else dp(28)
    }

    private fun gridSpanCount(): Int {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val cardDp = if (widthDp < 600) 110 else 150
        return (widthDp / cardDp).toInt().coerceIn(2, 6)
    }

    private inner class TitleAdapter(
        private val onSelect: (CloudTitle) -> Unit,
        private val onToggleFavorite: (CloudTitle) -> Unit,
    ) : RecyclerView.Adapter<TitleAdapter.VH>() {

        private var items: List<CloudTitle> = emptyList()
        private var favs: Set<String> = emptySet()
        private var showQualityBadge: Boolean = true

        fun submit(list: List<CloudTitle>, favorites: Set<String>, qualityBadge: Boolean) {
            items = list
            favs = favorites
            showQualityBadge = qualityBadge
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = FrameLayout(parent.context).apply {
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                clipToOutline = true
                background = cardBackground(focused = false)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(196),
                ).apply { setMargins(dp(5), dp(5), dp(5), dp(9)) }
            }
            val img = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#0D141D"))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            card.addView(img)

            val scrim = View(parent.context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(0xE6070B12.toInt(), 0x33070B12, 0x00070B12),
                )
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(76),
                    Gravity.BOTTOM,
                )
            }
            card.addView(scrim)

            val label = TextView(parent.context).apply {
                textSize = 12.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#F8FAFC"))
                setPadding(dp(10), dp(6), dp(10), dp(9))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM,
                )
            }
            card.addView(label)

            return VH(card, img, label)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val isFav = item.productId in favs
            val prefix = when {
                isFav -> "♥ "
                item.isRecent -> "★ "
                else -> ""
            }
            holder.label.text = "$prefix${item.name}"
            CoverImageLoader.load(scope, holder.image, item.imageUrl)
            holder.card.setOnFocusChangeListener { v, hasFocus ->
                v.background = cardBackground(focused = hasFocus)
                v.scaleX = if (hasFocus) 1.04f else 1.0f
                v.scaleY = if (hasFocus) 1.04f else 1.0f
                v.elevation = if (hasFocus) dp(10).toFloat() else 0f
            }
            holder.card.setOnClickListener { onSelect(item) }
            holder.card.setOnLongClickListener {
                onToggleFavorite(item)
                true
            }
            holder.card.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_BUTTON_Y || keyCode == KeyEvent.KEYCODE_MENU)
                ) {
                    onToggleFavorite(item)
                    true
                } else {
                    false
                }
            }
        }

        override fun getItemCount(): Int = items.size

        inner class VH(
            val card: FrameLayout,
            val image: ImageView,
            val label: TextView,
        ) : RecyclerView.ViewHolder(card)
    }
}
