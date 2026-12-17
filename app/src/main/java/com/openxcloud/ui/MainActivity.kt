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
import android.widget.ImageButton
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
    private lateinit var libraryCache: LibraryCache
    private val api = XCloudApiClient()

    private var sessionAuth: XCloudSessionAuth? = null
    private var allTitles: List<CloudTitle> = emptyList()
    private var recentTitles: List<CloudTitle> = emptyList()
    /** productId -> the session service's title id, which is what the stream API takes. */
    private val launchIds = HashMap<String, String>()
    private var accountTitleCount = 0
    private var lastAccountError = ""
    private var lastAuthError = ""
    private var favoriteIds: Set<String> = emptySet()
    private var filterMode: LibraryFilterMode = LibraryFilterMode.ALL
    private var searchQuery: String = ""
    private var authJob: Job? = null
    private var catalogJob: Job? = null
    private var link: LinkState = LinkState.LOADING
    private var pendingDeviceCode: DeviceCodeResponse? = null

    private lateinit var content: LinearLayout
    private lateinit var headerStatus: TextView
    private lateinit var statusDot: TextView
    private lateinit var accountBtn: ImageButton
    private lateinit var searchRow: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchToggleBtn: ImageButton
    private lateinit var tabsBar: LinearLayout
    private lateinit var tabAll: TextView
    private lateinit var tabRecent: TextView
    private lateinit var tabFavorites: TextView
    private lateinit var grid: RecyclerView
    private lateinit var emptyState: LinearLayout

    private lateinit var signInOverlay: FrameLayout
    private lateinit var authCodeText: TextView
    private lateinit var authHintText: TextView
    private lateinit var authStatusText: TextView
    private lateinit var authRetryBtn: Button

    private lateinit var settingsOverlay: FrameLayout
    private lateinit var languageOverlay: FrameLayout

    /** What the bottom-left dot reports: the app's link to Xbox, not the game's stream. */
    private enum class LinkState { LOADING, SYNCED, OFFLINE }

    private companion object {
        const val REQ_AUDIO = 4101
    }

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
        libraryCache = LibraryCache(this)
        favoriteIds = favoritesStore.getAll()
        allTitles = libraryCache.catalog(catalogueKey()).orEmpty()
        buildUi()
        if (allTitles.isNotEmpty()) showLibrary()
        loadCatalogue()
        // A still-valid GSSV token makes a relaunch instant: fetching it costs four Microsoft
        // round trips, so only pay that when the cached session has actually lapsed.
        val cached = authRepo.cachedSession()
        if (cached != null) {
            sessionAuth = cached
            updateAccountButton()
            scope.launch { onAuthenticated(cached) }
        } else if (authRepo.hasSavedRefreshToken()) {
            silentSignIn()
        }
    }

    private fun catalogueKey(): String =
        settings.resolvedMarket() + "|" + settings.resolvedLanguageTag()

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
        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#070B14")) }
        root.addView(
            StarfieldView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            },
        )

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setPadding(edge(), dp(10), edge(), dp(8))
        }
        root.addView(content)

        // ---- top bar: logo | section tabs | search | settings
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(52),
            ).apply { bottomMargin = dp(10) }
        }
        topBar.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_logo)
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            },
        )

        tabsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = cardBackground(focused = false, fill = "#14203A")
            setPadding(dp(6), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
            }
        }
        tabAll = makeTab(t("library.all"), LibraryFilterMode.ALL)
        tabRecent = makeTab(t("library.recent"), LibraryFilterMode.RECENT)
        tabFavorites = makeTab("♥", LibraryFilterMode.FAVORITES)
        tabsBar.addView(tabAll)
        tabsBar.addView(tabRecent)
        tabsBar.addView(tabFavorites)
        topBar.addView(tabsBar)

        accountBtn = circularButton(R.drawable.ic_account) { onAccountTapped() }
        topBar.addView(accountBtn)
        searchToggleBtn = circularButton(R.drawable.ic_search) { toggleSearch() }
        topBar.addView(searchToggleBtn)
        topBar.addView(circularButton(R.drawable.ic_settings) { toggleSettings(true) })
        content.addView(topBar)

        // ---- search row (hidden until asked for)
        searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
        searchInput = EditText(this).apply {
            hint = t("search.hint")
            setHintTextColor(Color.parseColor("#6C7A92"))
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 14f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = cardBackground(focused = false, fill = "#121A2B")
            setPadding(dp(18), dp(10), dp(18), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnFocusChangeListener { v, hasFocus ->
                v.background = cardBackground(focused = hasFocus, fill = "#121A2B")
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    applyFilter()
                }
            })
        }
        searchRow.addView(searchInput)
        searchRow.addView(makePill(t("back")) {
            searchInput.setText("")
            searchRow.visibility = View.GONE
            toggleSearchIcon(active = false)
        })
        content.addView(searchRow)

        // ---- cover wall
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, gridSpanCount())
            adapter = titleAdapter
            itemAnimator = null
            clipToPadding = false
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
                    setTextColor(Color.parseColor("#93A1B6"))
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

        // ---- bottom bar: wordmark + state on the left, controller hints on the right
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), dp(4), dp(2))
        }
        val bottomLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bottomLeft.addView(
            TextView(this).apply {
                text = "open-xCloud"
                textSize = 13f
                letterSpacing = 0.18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#E9EFF7"))
            },
        )
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = TextView(this).apply {
            text = "●"
            textSize = 12f
            setTextColor(Color.parseColor("#E7B03B"))
            setPadding(0, 0, dp(5), 0)
        }
        statusRow.addView(statusDot)
        headerStatus = TextView(this).apply {
            text = t("status.loading")
            textSize = 11.5f
            setTextColor(Color.parseColor("#7C8BA1"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusRow.addView(headerStatus)
        bottomLeft.addView(statusRow)
        bottomBar.addView(bottomLeft)

        bottomBar.addView(glyphHint("A", t("play")))
        bottomBar.addView(glyphHint("X", t("search.hint").substringBefore(' ')))
        bottomBar.addView(glyphHint("Y", t("settings")))
        content.addView(bottomBar)

        root.addView(buildSignInOverlay())
        root.addView(buildSettingsOverlay())
        root.addView(buildLanguageOverlay())
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            content.setPadding(edge() + bars.left, dp(10) + bars.top, edge() + bars.right, dp(8) + bars.bottom)
            insets
        }
        updateTabs()
    }

    private fun toggleSearch() {
        val show = searchRow.visibility != View.VISIBLE
        searchRow.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            searchInput.requestFocus()
            searchInput.postDelayed({
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }, 120)
        } else {
            searchInput.setText("")
        }
        toggleSearchIcon(active = show)
    }

    private fun toggleSearchIcon(active: Boolean) {
        searchToggleBtn.alpha = if (active) 1f else 0.85f
        searchToggleBtn.background = cardBackground(focused = active, fill = "#14203A")
    }

    private fun makeTab(label: String, mode: LibraryFilterMode): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        setTypeface(null, Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(dp(6), dp(8), dp(6), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        setOnClickListener {
            filterMode = mode
            updateTabs()
            applyFilter()
        }
    }

    private fun updateTabs() {
        for ((view, mode) in listOf(tabAll to LibraryFilterMode.ALL, tabRecent to LibraryFilterMode.RECENT, tabFavorites to LibraryFilterMode.FAVORITES)) {
            val active = filterMode == mode
            view.setTextColor(Color.parseColor(if (active) "#FFFFFF" else "#8C97AC"))
            view.background = if (active) {
                GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(Color.parseColor("#1F3357"))
                }
            } else {
                null
            }
        }
    }

    private fun glyphHint(glyph: String, label: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), 0, dp(2), 0)
        addView(
            TextView(this@MainActivity).apply {
                text = glyph
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#08120A"))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#7BE33A"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            },
        )
        addView(
            TextView(this@MainActivity).apply {
                text = label
                textSize = 11.5f
                setTextColor(Color.parseColor("#A8B4C7"))
                setPadding(dp(6), 0, dp(4), 0)
            },
        )
    }

    private fun circularButton(iconRes: Int, onClick: () -> Unit): ImageButton = ImageButton(this).apply {
        setImageResource(iconRes)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setBackgroundColor(Color.TRANSPARENT)
        background = cardBackground(focused = false, fill = "#14203A")
        setPadding(dp(11), dp(11), dp(11), dp(11))
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(8) }
        setOnClickListener { onClick() }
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

    private fun buildLanguageOverlay(): FrameLayout {
        languageOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F504070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        return languageOverlay
    }

    private fun toggleLanguagePicker(open: Boolean) {
        if (open) {
            languageOverlay.removeAllViews()
            languageOverlay.addView(buildLanguagePicker())
        }
        languageOverlay.visibility = if (open) View.VISIBLE else View.GONE
    }

    private fun buildLanguagePicker(): View {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(edge() + dp(4), dp(20), edge() + dp(4), dp(24))
        }
        column.addView(
            TextView(this).apply {
                text = t("settings.language")
                textSize = 22f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#F1F5F9"))
                setPadding(dp(4), 0, 0, dp(10))
            },
        )
        AppLanguage.entries.forEach { option ->
            column.addView(
                settingsRow(option.label, if (option == settings.language) "✓" else "") {
                    settings.language = option
                    recreate()
                },
            )
        }
        column.addView(
            makePill(t("back")) { toggleLanguagePicker(false) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) }
            },
        )
        scroll.addView(column)
        return scroll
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
        column.addView(
            settingsRow(t("settings.display"), t(settings.fit.labelKey)) {
                settings.fit = when (settings.fit) {
                    StreamFit.FIT -> StreamFit.FILL
                    StreamFit.FILL -> StreamFit.FIT
                }
                toggleSettings(true)
            },
        )
        column.addView(sectionHeader(t("settings.app")))
        column.addView(
            settingsRow(t("settings.language"), settings.language.label) {
                toggleSettings(false)
                toggleLanguagePicker(true)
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
                    libraryCache.clearAccount()
                    sessionAuth = null
                    recentTitles = emptyList()
                    launchIds.clear()
                    accountTitleCount = 0
                    updateAccountButton()
                    toggleSettings(false)
                    applyFilter()
                } else {
                    toggleSettings(false)
                    startSignIn()
                }
            },
        )
        column.addView(sectionHeader(t("settings.diagnostics")))
        column.addView(
            TextView(this).apply {
                text = diagnosticsText()
                textSize = 11.5f
                setTextColor(Color.parseColor("#8B99AD"))
                typeface = android.graphics.Typeface.MONOSPACE
                setPadding(dp(4), dp(4), dp(4), dp(8))
            },
        )
        column.addView(
            makePill(t("settings.copy")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("open-xCloud diagnostics", diagnosticsText()))
                Toast.makeText(this@MainActivity, t("settings.copied"), Toast.LENGTH_SHORT).show()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10) }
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

    private fun diagnosticsText(): String = buildString {
        appendLine("signedIn=" + (sessionAuth != null))
        appendLine("regionHost=" + (sessionAuth?.host ?: "-"))
        appendLine("titleHost=" + api.lastWorkingHost.ifBlank { "-" })
        appendLine("regions=" + (sessionAuth?.regions?.size ?: 0))
        appendLine("catalog=" + allTitles.size)
        appendLine("accountTitles=" + accountTitleCount)
        appendLine("launchIds=" + launchIds.size)
        appendLine("recent=" + recentTitles.size)
        appendLine("authError=" + lastAuthError.ifBlank { "-" })
        appendLine("titlesError=" + lastAccountError.ifBlank { "-" })
        val crash = com.openxcloud.OpenXCloudApp.last(this@MainActivity)
        append("lastCrash=" + if (crash.isBlank()) "-" else crash.take(1200))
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
                paintLink(LinkState.LOADING)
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
                libraryCache.saveCatalog(catalogueKey(), titles)
                paintLink(LinkState.SYNCED)
                showLibrary()
            } catch (e: Exception) {
                headerStatus.text = e.message ?: t("stream.failed")
                paintLink(LinkState.OFFLINE)
                if (allTitles.isEmpty()) {
                    emptyState.visibility = View.VISIBLE
                    grid.visibility = View.GONE
                    searchRow.visibility = View.GONE
                }
            }
        }
    }

    private fun showLibrary() {
        emptyState.visibility = View.GONE
        grid.visibility = View.VISIBLE
        searchRow.visibility = if (searchRow.visibility == View.VISIBLE) View.VISIBLE else View.GONE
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
        titleAdapter.submit(
            filtered,
            favoriteIds,
            signedIn = sessionAuth != null,
            launchable = launchIds.keys.toSet(),
        )
        headerStatus.text = if (sessionAuth == null) {
            t("status.notsigned") + "  ·  " + t("library.count").format(allTitles.size)
        } else if (launchIds.isEmpty() && lastAccountError.isNotEmpty()) {
            lastAccountError.take(72)
        } else {
            (sessionAuth?.regions?.firstOrNull { it.baseUri == sessionAuth?.host }?.name
                ?: t("status.connected")) + "  ·  " + t("library.count").format(allTitles.size) +
                if (accountTitleCount > 0) "  ·  " + t("status.synced") else ""
        }
    }

    private fun paintLink(state: LinkState) {
        link = state
        if (!::statusDot.isInitialized) return
        statusDot.setTextColor(
            Color.parseColor(
                when (state) {
                    LinkState.SYNCED -> "#7BE33A"
                    LinkState.LOADING -> "#E7B03B"
                    LinkState.OFFLINE -> "#E0534D"
                },
            ),
        )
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

    private var pendingLaunch: CloudTitle? = null

    private fun launchGame(title: CloudTitle) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            pendingLaunch = title
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
            return
        }
        startStream(title)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_AUDIO) return
        val title = pendingLaunch
        pendingLaunch = null
        // Stream without a microphone if the permission is refused; video still plays.
        if (title != null) startStream(title)
    }

    private fun startStream(title: CloudTitle) {
        val auth = sessionAuth ?: return
        val launchTitleId = launchIds[title.productId]
        if (launchTitleId.isNullOrBlank()) {
            Toast.makeText(
                this,
                if (title.cloudPlayable) {
                    "This game is not in your cloud library. Sign in with the account that owns it."
                } else {
                    "This title does not stream on cloud."
                },
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val quality = settings.quality
        val intent = Intent(this, StreamActivity::class.java).apply {
            putExtra(
                StreamActivity.EXTRA_HOST,
                api.lastWorkingHost.takeIf { it.isNotBlank() } ?: auth.host,
            )
            putExtra(StreamActivity.EXTRA_GS_TOKEN, auth.gsToken)
            putExtra(StreamActivity.EXTRA_TITLE_ID, launchTitleId)
            putExtra(StreamActivity.EXTRA_TITLE_NAME, title.name)
            putExtra(StreamActivity.EXTRA_WIDTH, quality.width)
            putExtra(StreamActivity.EXTRA_HEIGHT, quality.height)
            putExtra(StreamActivity.EXTRA_BITRATE_KBPS, quality.bitrateKbps)
            putExtra(StreamActivity.EXTRA_HUD, settings.hudEnabled)
            putExtra(StreamActivity.EXTRA_RUMBLE, settings.rumbleEnabled)
            putExtra(StreamActivity.EXTRA_DEADZONE, settings.deadzone)
            putExtra(StreamActivity.EXTRA_LANGUAGE, settings.language.tag)
            putExtra(StreamActivity.EXTRA_FIT, settings.fit.name)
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
        if (!::accountBtn.isInitialized) return
        accountBtn.setColorFilter(
            Color.parseColor(if (sessionAuth != null) "#7BE33A" else "#EEF3F5"),
        )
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
                lastAuthError = e.message.orEmpty()
                authStatusText.text = "${t("signin.failed")}\n${lastAuthError}"
                headerStatus.text = "login: " + lastAuthError.take(70)
                authRetryBtn.visibility = View.VISIBLE
                pendingDeviceCode = null
            }
        }
    }

    private suspend fun onAuthenticated(auth: XCloudSessionAuth) {
        sessionAuth = auth
        runCatching { updateAccountButton() }
        // The account list from the last launch is enough to make tiles launchable straight away;
        // the network answer only has to confirm it.
        if (launchIds.isEmpty()) {
            val saved = libraryCache.account()
            if (saved.isNotEmpty()) {
                applyAccountTitles(saved)
                applyFilter()
            }
        }
        headerStatus.text = t("status.loading")
        paintLink(LinkState.LOADING)
        runCatching { api.fetchTitles(auth.host, auth.gsToken) }
            .onSuccess { accountTitles ->
                libraryCache.saveAccount(accountTitles)
                applyAccountTitles(accountTitles)
                if (accountTitles.isNotEmpty()) {
                    val byId = LinkedHashMap<String, CloudTitle>()
                    accountTitles.forEach { byId[it.productId] = it }
                    allTitles.forEach { byId.putIfAbsent(it.productId, it) }
                    allTitles = byId.values.sortedBy { it.name.lowercase() }
                }
                paintLink(LinkState.SYNCED)
            }
            .onFailure { failure ->
                lastAccountError = failure.message.orEmpty()
                paintLink(LinkState.OFFLINE)
            }
        if (allTitles.isEmpty()) loadCatalogue() else applyFilter()
    }

    private fun applyAccountTitles(titles: List<CloudTitle>) {
        accountTitleCount = titles.size
        val recents = mutableListOf<CloudTitle>()
        titles.forEach { candidate ->
            launchIds[candidate.productId] = candidate.titleId
            if (candidate.isRecent) recents.add(candidate)
        }
        recentTitles = recents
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
        private var signedIn: Boolean = false
        private var launchable: Set<String> = emptySet()

        fun submit(list: List<CloudTitle>, favorites: Set<String>, signedIn: Boolean, launchable: Set<String>) {
            items = list
            favs = favorites
            this.signedIn = signedIn
            this.launchable = launchable
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val widthPx = resources.displayMetrics.widthPixels - 2 * edge() - 2 * gridSpanCount() * dp(5)
            val cardWidth = (widthPx / gridSpanCount()).coerceAtLeast(dp(90))
            val posterHeight = (cardWidth * 1.46f).toInt()

            val column = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(dp(5), dp(6), dp(5), dp(10)) }
            }

            val poster = FrameLayout(parent.context).apply {
                background = cardBackground(focused = false, fill = "#0D1420", strokeColor = "#233046")
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    posterHeight,
                )
            }
            val img = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#0B111C"))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            poster.addView(img)

            column.addView(poster)

            val caption = TextView(parent.context).apply {
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(null, Typeface.BOLD)
                letterSpacing = 0.04f
                setTextColor(Color.parseColor("#E9EFF7"))
                setPadding(dp(2), dp(8), dp(2), 0)
            }
            column.addView(caption)

            return VH(column, poster, img, caption)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val isFav = item.productId in favs
            val prefix = when {
                isFav -> "♥ "
                item.isRecent -> "★ "
                else -> ""
            }
            holder.label.text = "$prefix${item.name}".uppercase()
            // Signed in, a tile with no session title id is a catalogue entry you cannot start on
            // this account: keep it visible but quiet.
            val startable = !signedIn || item.productId in launchable
            holder.card.alpha = if (startable) 1f else 0.45f
            CoverImageLoader.load(scope, holder.image, item.imageUrl)
            holder.card.setOnFocusChangeListener { _, hasFocus ->
                holder.poster.background = cardBackground(focused = hasFocus, fill = "#0D1420", strokeColor = "#233046")
                holder.card.scaleX = if (hasFocus) 1.05f else 1.0f
                holder.card.scaleY = if (hasFocus) 1.05f else 1.0f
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
            val card: LinearLayout,
            val poster: FrameLayout,
            val image: ImageView,
            val label: TextView,
        ) : RecyclerView.ViewHolder(card)
    }
}
