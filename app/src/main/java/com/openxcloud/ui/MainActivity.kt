package com.openxcloud.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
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
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.openxcloud.R
import com.openxcloud.api.AppRelease
import com.openxcloud.api.CloudTitle
import com.openxcloud.api.UpdateClient
import com.openxcloud.api.XCloudApiClient
import com.openxcloud.api.localizedChangelog
import com.openxcloud.api.parseChangelogs
import com.openxcloud.api.sameVersion
import com.openxcloud.auth.AuthRepository
import com.openxcloud.auth.DeviceCodeResponse
import com.openxcloud.auth.XCloudSessionAuth
import com.openxcloud.diagnostics.Diagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The library: every game on Xbox Cloud Gaming, browsable before signing in, with the account,
 * settings and stream entry points on top. Signing in adds the titles the account owns.
 */
class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var authRepo: AuthRepository
    private lateinit var favoritesStore: FavoritesStore
    private lateinit var settings: SettingsStore
    private lateinit var libraryCache: LibraryCache
    private lateinit var entitlements: EntitlementStore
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
    /** Everything the account is entitled to start, from the session service's own flags. */
    private var entitledKeys: Set<String> = emptySet()
    /** Product ids on the Game Pass cloud shelf: everything else in the catalogue needs buying. */
    private var gamePassKeys: Set<String> = emptySet()
    private var filterMode: LibraryFilterMode = LibraryFilterMode.ALL
    private var searchQuery: String = ""
    private var authJob: Job? = null
    private var catalogJob: Job? = null
    private var refreshJob: Job? = null
    private var expandedSetting: String? = null
    private var diagnosticsVisible = false
    private var catalogueMillis = -1L
    private var accountMillis = -1L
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
    private lateinit var tabMine: TextView
    private lateinit var tabFavorites: TextView
    private lateinit var refreshLayout: SwipeRefreshLayout
    private lateinit var grid: RecyclerView
    private lateinit var emptyState: LinearLayout

    private lateinit var signInOverlay: FrameLayout
    private lateinit var authCodeText: TextView
    private lateinit var authHintText: TextView
    private lateinit var authStatusText: TextView
    private lateinit var authRetryBtn: Button

    private lateinit var settingsOverlay: FrameLayout

    private lateinit var exitOverlay: FrameLayout

    /** The settings list itself, so a rebuild can be put back where it was. */
    private var settingsScroll: ScrollView? = null

    /** The direction the left stick was last pushed, so a held stick moves focus once. */
    private var stickDirection = 0

    /** What had the focus when a panel opened, so closing it puts the focus back there. */
    private var overlayToReturnTo: View? = null

    /** The system bar insets, so the panels stay inside the screen the dashboard sits in. */
    private var insetTop = 0
    private var insetLeft = 0
    private var insetRight = 0
    private var insetBottom = 0
    private lateinit var languageOverlay: FrameLayout
    private lateinit var fitOverlay: FrameLayout
    /** Collapsed by default: the settings page shows categories, not every row. */
    private var sistemaVisible = false
    private var controlsVisible = false
    private var streamingVisible = false
    private lateinit var appMenuOverlay: FrameLayout
    private lateinit var gameMenuOverlay: FrameLayout
    private lateinit var updateOverlay: FrameLayout

    private lateinit var ticker: MarqueeStrip
    private var updateCheckedSilently = false
    private val updateClient = UpdateClient()
    private var updateReleases: List<AppRelease> = emptyList()
    private var updateLoading = false
    private var updateBusy = false
    private var updateMismatch = false
    private var updateStatus = ""

    private enum class BadgeState { NONE, GAME_PASS, BUY, REFUSED }

    /** What the bottom-left dot reports: the app's link to Xbox, not the game's stream. */
    private enum class LinkState { LOADING, SYNCED, OFFLINE }

    private companion object {
        /** Only hosts that actually resolve: the rest of the old list did not exist. */
        val SERVER_REGIONS = listOf("", "uks", "eus", "wus", "weu", "neu", "scus")

        val SERVER_REGION_NAMES = listOf(
            "", "region.ukSouth", "region.eastUs", "region.westUs",
            "region.westEurope", "region.northEurope", "region.southCentralUs",
        )
        const val REQ_AUDIO = 4101

        /** A stick has to be pushed this far before it counts as a press of the D-pad. */
        private const val STICK_THRESHOLD = 0.55f

        /** What a control that does not line up with the focused one costs, so rows stay a column. */
        private const val LINED_UP_PENALTY = 10_000_000

        /** Region prefixes the server picker walks, in order. */
    }

    private val titleAdapter = TitleAdapter(
        onSelect = { title -> onTitleSelected(title) },
        onLongPress = { title -> showGameMenu(title) },
    )

    private fun t(key: String): String = Strings.of(settings.language)(key)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = onAppBack()
            },
        )
        authRepo = AuthRepository(this)
        favoritesStore = FavoritesStore(this)
        settings = SettingsStore(this)
        Skin.apply(settings.theme, this)
        // Names the old picker offered that never resolved are dropped rather than carried into a
        // sign-in that would fail on DNS.
        if (settings.serverRegion.isNotBlank() && settings.serverRegion !in SERVER_REGIONS) {
            Diagnostics.event("cleared unknown server region " + settings.serverRegion)
            settings.serverRegion = ""
        }
        api.preferredRegion = settings.serverRegion
        libraryCache = LibraryCache(this)
        entitlements = EntitlementStore(this)
        favoriteIds = favoritesStore.getAll()
        allTitles = libraryCache.catalog(catalogueKey()).orEmpty()
        gamePassKeys = allTitles.map { it.productId.lowercase() }.toSet()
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
        if (sessionAuth != null && (authRepo.gamertag() == null || authRepo.gamerpic() == null)) {
            // Accounts that signed in before the profile was collected get it on this launch.
            scope.launch {
                runCatching { authRepo.resolveGamertag() }
                updateAccountButton()
            }
        }
    }

    /** Back inside the app: close the surface that is open before Android leaves it. */
    private fun onAppBack() {
        when {
            ::languageOverlay.isInitialized && languageOverlay.visibility == View.VISIBLE -> {
                toggleLanguagePicker(false)
                toggleSettings(true)
            }
            ::fitOverlay.isInitialized && fitOverlay.visibility == View.VISIBLE -> {
                toggleFitPicker(false)
                toggleSettings(true)
            }
            ::updateOverlay.isInitialized && updateOverlay.visibility == View.VISIBLE -> {
                toggleUpdate(false)
            }
            ::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE -> {
                toggleSettings(false)
            }
            ::appMenuOverlay.isInitialized && appMenuOverlay.visibility == View.VISIBLE -> {
                toggleAppMenu(false)
            }
            ::gameMenuOverlay.isInitialized && gameMenuOverlay.visibility == View.VISIBLE -> {
                hideGameMenu()
            }
            ::signInOverlay.isInitialized && signInOverlay.visibility == View.VISIBLE -> {
                setOverlayShown(signInOverlay, false)
            }
            ::exitOverlay.isInitialized && exitOverlay.visibility == View.VISIBLE -> {
                toggleExitConfirm(false)
            }
            ::searchRow.isInitialized && searchRow.visibility == View.VISIBLE -> {
                toggleSearch()
            }
            else -> toggleExitConfirm(true)
        }
    }

    private fun catalogueKey(): String =
        settings.resolvedMarket() + "|" + settings.resolvedLanguageTag()

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshBackdropBlur()
    }

    override fun onResume() {
        super.onResume()
        if (::grid.isInitialized) applyFilter()
        // Coming back from the stream or the installer: never leave the library blurred.
        refreshBackdropBlur()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (grid.layoutManager as? GridLayoutManager)?.spanCount = gridSpanCount()
        applyTabFaces()
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Skin.color("#070B14")) }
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
            LogoView(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(44))
                setOnClickListener { toggleAppMenu(true) }
            },
        )

        tabsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = cardBackground(focused = false, fill = "#14203A", radiusDp = 22)
            clipToOutline = true
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
            }
        }
        tabAll = makeTab(t("library.all"), LibraryFilterMode.ALL)
        tabMine = makeTab(t("library.mineShort"), LibraryFilterMode.OWNED)
        tabFavorites = makeTab("♥", LibraryFilterMode.FAVORITES)
        applyTabFaces()
        tabsBar.addView(tabAll)
        tabsBar.addView(tabMine)
        tabsBar.addView(tabFavorites)
        topBar.addView(tabsBar)

        accountBtn = circularButton(R.drawable.ic_account) { onAccountTapped() }
        topBar.addView(accountBtn)
        searchToggleBtn = circularButton(R.drawable.ic_search) { toggleSearch() }
        topBar.addView(searchToggleBtn)
        topBar.addView(circularButton(R.drawable.ic_settings) { toggleSettings(true) })
        content.addView(topBar)
        content.addView(
            MarqueeStrip(this).also { ticker = it }.apply {
                setText(t("home.ticker"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(30),
                ).apply {
                    topMargin = dp(6)
                    bottomMargin = dp(6)
                }
            },
        )
        refreshTicker()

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
            setHintTextColor(Skin.color("#6C7A92"))
            setTextColor(Skin.color("#F1F5F9"))
            textSize = 14f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            defaultFocusHighlightEnabled = false
            background = cardBackground(focused = false, fill = "#121A2B", radiusDp = 20)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnFocusChangeListener { v, hasFocus ->
                v.background = cardBackground(focused = hasFocus, fill = "#121A2B", radiusDp = 20)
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
        refreshLayout = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(Skin.color("#7BE33A"), Skin.color("#4CC2FF"))
            setProgressBackgroundColorSchemeColor(Skin.color("#14203A"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            visibility = View.GONE
            setOnRefreshListener { refreshLibrary() }
        }
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, gridSpanCount())
            adapter = titleAdapter
            itemAnimator = null
            clipToPadding = false
            clipChildren = false
            setPadding(0, dp(4), 0, dp(8))
        }
        refreshLayout.addView(grid)
        content.addView(refreshLayout)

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
                    setTextColor(Skin.color("#F1F5F9"))
                    gravity = Gravity.CENTER
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = t("guest.body")
                    textSize = 14f
                    setTextColor(Skin.color("#93A1B6"))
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
            if (Skin.neon) {
                background = cardBackground(focused = false, fill = "#121A2B", strokeColor = "#1B2431", radiusDp = 12)
                elevation = dp(6).toFloat()
                setPadding(dp(14), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            } else {
                setPadding(dp(4), dp(10), dp(4), dp(2))
            }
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
                setTextColor(Skin.color("#E9EFF7"))
            },
        )
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = TextView(this).apply {
            text = "●"
            textSize = 12f
            setTextColor(Skin.color("#E7B03B"))
            setPadding(0, 0, dp(5), 0)
        }
        statusRow.addView(statusDot)
        headerStatus = TextView(this).apply {
            text = t("status.loading")
            textSize = 11.5f
            setTextColor(Skin.color("#7C8BA1"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusRow.addView(headerStatus)
        bottomLeft.addView(statusRow)
        bottomBar.addView(bottomLeft)

        // The corner reports the link, so tapping it goes where the answer belongs: sign in when
        // the session is not started, settings once it is.
        bottomLeft.isClickable = true
        bottomLeft.setOnClickListener {
            if (sessionAuth == null) startSignIn() else toggleSettings(true)
        }

        // The legend doubles as touch controls: on a phone the glyph is the shortcut.
        bottomBar.addView(glyphHint("A", t("play")) { playFocusedTile() })
        bottomBar.addView(glyphHint("X", t("search.hint").substringBefore(' ')) { toggleSearch() })
        bottomBar.addView(glyphHint("Y", t("settings")) { toggleSettings(true) })
        content.addView(bottomBar)

        if (SnowView.isInSeason()) {
            // Over the library and under every overlay: it never takes a touch, and a dialog
            // stays readable while it falls.
            root.addView(
                SnowView(this),
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            root.addView(
                SantaView(this),
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        } else {
            // Outside December, gentle falling and twinkling stars drift across the shell.
            root.addView(
                FallingStarsView(this),
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        root.addView(buildSignInOverlay())
        root.addView(buildSettingsOverlay())
        root.addView(buildLanguageOverlay())
        root.addView(buildFitOverlay())
        root.addView(buildUpdateOverlay())
        root.addView(buildExitOverlay())
        root.addView(buildAppMenuOverlay())
        root.addView(buildGameMenuOverlay())
        setContentView(root)
        checkForUpdatesSilently()

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            insetTop = bars.top
            insetBottom = bars.bottom
            insetLeft = bars.left
            insetRight = bars.right
            content.setPadding(edge() + bars.left, dp(10) + bars.top, edge() + bars.right, dp(8) + bars.bottom)
            // A panel over the dashboard keeps clear of the same bars, so a row can never end up
            // under the clock or behind the navigation bar.
            settingsScroll?.setPadding(insetLeft, insetTop, insetRight, insetBottom)
            insets
        }
        updateTabs()
    }

    private fun toggleSearch() {
        val show = searchRow.visibility != View.VISIBLE
        Diagnostics.event("search ${if (show) "opened" else "closed"}")
        searchRow.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            emptyState.visibility = View.GONE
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
        searchToggleBtn.alpha = if (active) 1f else 0.9f
        searchToggleBtn.background = circleBackground(
            focused = active || searchToggleBtn.hasFocus(),
            fill = "#14203A",
        )
    }

    private fun makeTab(label: String, mode: LibraryFilterMode): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        setTypeface(null, Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(dp(6), dp(6), dp(6), dp(6))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        isFocusable = true
        defaultFocusHighlightEnabled = false
        setOnFocusChangeListener { _, _ -> updateTabs() }
        setOnClickListener {
            filterMode = mode
            updateTabs()
            applyFilter()
        }
    }

    /** Portrait has no room for two long labels, so the first two tabs become the Xbox glyphs. */
    /** Shoulder buttons walk the library tabs left and right, in the order they are drawn. */
    private fun cycleTab(delta: Int) {
        val modes = listOf(LibraryFilterMode.ALL, LibraryFilterMode.OWNED, LibraryFilterMode.FAVORITES)
        val index = modes.indexOf(filterMode).coerceAtLeast(0)
        filterMode = modes[(index + delta).mod(modes.size)]
        updateTabs()
        applyFilter()
    }

    private fun applyTabFaces() {
        if (!::tabAll.isInitialized || !::tabMine.isInitialized) return
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        // Landscape has the room for words, and the words are what the tabs actually filter by.
        tabAll.text = if (portrait) "" else t("library.allShort")
        tabAll.contentDescription = t("library.allShort")
        tabMine.text = if (portrait) "" else t("library.mineShort")
        tabMine.contentDescription = t("library.mineShort")
        tabFavorites.text = if (portrait) "\u2665" else t("library.favourites")
        tabFavorites.contentDescription = t("library.favourites")
        setTabIcon(tabAll, if (portrait) R.drawable.ic_home else 0)
        setTabIcon(tabMine, if (portrait) R.drawable.ic_library else 0)
        updateTabs()
    }

    private fun setTabIcon(tab: TextView, iconRes: Int) {
        if (iconRes == 0) {
            tab.setCompoundDrawables(null, null, null, null)
            return
        }
        val icon = getDrawable(iconRes)?.mutate() ?: return
        val size = dp(22)
        icon.setBounds(0, 0, size, size)
        tab.setCompoundDrawables(null, icon, null, null)
    }

    private fun updateTabs() {
        for ((view, mode) in listOf(tabAll to LibraryFilterMode.ALL, tabMine to LibraryFilterMode.OWNED, tabFavorites to LibraryFilterMode.FAVORITES)) {
            val active = filterMode == mode
            val focused = view.hasFocus()
            val tint = Skin.color(if (active || focused) "#FFFFFF" else "#8C97AC")
            view.setTextColor(tint)
            view.compoundDrawableTintList = ColorStateList.valueOf(tint)
            view.background = if (Skin.neon) {
                val r = dp(10).toFloat()
                when {
                    active -> {
                        val body = GradientDrawable().apply {
                            cornerRadius = r
                            setColor(Color.parseColor("#8C44475A"))
                            if (focused) setStroke(dp(2), Color.parseColor("#F8F8F2"))
                        }
                        val underline = GradientDrawable(
                            GradientDrawable.Orientation.LEFT_RIGHT,
                            intArrayOf(Color.parseColor("#BD93F9"), Color.parseColor("#FF79C6")),
                        ).apply { cornerRadius = dp(2).toFloat() }
                        LayerDrawable(arrayOf(body, underline)).apply {
                            setLayerGravity(1, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
                            setLayerHeight(1, dp(3))
                            setLayerInset(1, dp(10), 0, dp(10), dp(2))
                        }
                    }
                    focused -> GradientDrawable().apply {
                        cornerRadius = r
                        setColor(Color.parseColor("#343646"))
                        setStroke(dp(2), Color.parseColor("#BD93F9"))
                    }
                    else -> null
                }
            } else {
                when {
                    active && focused -> GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(Skin.color("#1F3357"))
                        setStroke(dp(2), Skin.color("#7BE33A"))
                    }
                    active -> GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(Skin.color("#1F3357"))
                    }
                    focused -> GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(Skin.color("#14203A"))
                        setStroke(dp(2), Skin.color("#7BE33A"))
                    }
                    else -> null
                }
            }
        }
    }

    private fun glyphHint(glyph: String, label: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(8), dp(4))
            isClickable = true
            isFocusable = true
            defaultFocusHighlightEnabled = false
            setOnFocusChangeListener { v, hasFocus ->
                v.background = if (hasFocus) {
                    cardBackground(focused = true, fill = "#121A2B", radiusDp = 18)
                } else {
                    null
                }
            }
            setOnClickListener { onClick() }
            addView(
                TextView(this@MainActivity).apply {
                    text = glyph
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Skin.color("#08120A"))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        val glyphFill = if (Skin.neon) {
                            when (glyph) {
                                "A" -> Color.parseColor("#50FA7B")
                                "B" -> Color.parseColor("#FF5555")
                                "X" -> Color.parseColor("#8BE9FD")
                                "Y" -> Color.parseColor("#F1FA8C")
                                else -> Color.parseColor("#BD93F9")
                            }
                        } else {
                            Skin.color("#7BE33A")
                        }
                        setColor(glyphFill)
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = label
                    textSize = 11.5f
                    setTextColor(Skin.color("#A8B4C7"))
                    setPadding(dp(6), 0, dp(4), 0)
                },
            )
        }

    /** A on the legend: start whatever the user has highlighted, else the first cover. */
    private fun playFocusedTile() {
        val target = grid.findFocus() as? View
            ?: ((grid.layoutManager as? GridLayoutManager)?.findViewByPosition(0))
        target?.requestFocus()
        if (target == null) return
        val position = (grid.layoutManager as? GridLayoutManager)?.getPosition(target) ?: -1
        val title = titleAdapter.titleAt(position)
        if (title != null) onTitleSelected(title)
    }

    private fun circularButton(iconRes: Int, onClick: () -> Unit): ImageButton = ImageButton(this).apply {
        setImageResource(iconRes)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = circleBackground(focused = false, fill = "#14203A")
        clipToOutline = true
        setPadding(dp(11), dp(11), dp(11), dp(11))
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(8) }
        isFocusable = true
        isFocusableInTouchMode = false
        defaultFocusHighlightEnabled = false
        setOnFocusChangeListener { v, hasFocus ->
            if (v === accountBtn && sessionAuth != null && !authRepo.gamerpic().isNullOrBlank()) {
                v.foreground = if (hasFocus) {
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.TRANSPARENT)
                        setStroke(dp(2), Skin.color("#7BE33A"))
                    }
                } else {
                    null
                }
            } else {
                v.foreground = null
                v.background = circleBackground(focused = hasFocus, fill = "#14203A")
            }
        }
        setOnClickListener { onClick() }
    }

    private fun buildSignInOverlay(): FrameLayout {
        signInOverlay = FrameLayout(this).apply {
            setBackgroundColor(Skin.color("#EE04070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setPadding(insetLeft, insetTop, insetRight, insetBottom)
        }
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
                setTextColor(Skin.color("#F1F5F9"))
                gravity = Gravity.CENTER
            },
        )
        authHintText = TextView(this).apply {
            text = "${t("signin.step1")}  ·  ${t("signin.step2")}  ·  ${t("signin.step3")}"
            textSize = 13f
            setTextColor(Skin.color("#8B99AD"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        card.addView(authHintText)
        authCodeText = TextView(this).apply {
            text = "········"
            textSize = 40f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Skin.color("#7BE33A"))
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(6))
            setTextIsSelectable(true)
        }
        card.addView(authCodeText)
        authStatusText = TextView(this).apply {
            text = ""
            textSize = 12f
            setTextColor(Skin.color("#8B99AD"))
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
            makePill(t("back")) {
                setOverlayShown(signInOverlay, false)
            }.apply {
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
            setBackgroundColor(Skin.color("#EE04070C"))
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
            setBackgroundColor(Skin.color("#F504070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        return languageOverlay
    }

    private fun buildFitOverlay(): FrameLayout {
        fitOverlay = FrameLayout(this).apply {
            setBackgroundColor(Skin.color("#F504070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        return fitOverlay
    }

    private fun toggleFitPicker(open: Boolean) {
        if (open) {
            fitOverlay.removeAllViews()
            fitOverlay.addView(buildFitPicker())
        }
        setOverlayShown(fitOverlay, open)
    }

    private fun buildFitPicker(): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setPadding(insetLeft, insetTop, insetRight, insetBottom)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(edge() + dp(4), dp(20), edge() + dp(4), dp(24))
        }
        column.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(overlayBackButton { toggleFitPicker(false); toggleSettings(true) })
                addView(
                    TextView(this@MainActivity).apply {
                        text = t("settings.display")
                        textSize = 22f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Skin.color("#F1F5F9"))
                        setPadding(dp(12), 0, 0, dp(4))
                    },
                )
            },
        )
        StreamFit.entries.forEach { option ->
            column.addView(
                settingsRow(t(option.labelKey), if (option == settings.fit) "✓" else "") {
                    settings.fit = option
                    toggleFitPicker(false)
                    toggleSettings(true)
                },
            )
        }
        column.addView(
            makePill(t("back")) { toggleFitPicker(false); toggleSettings(true) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) }
            },
        )
        scroll.addView(column)
        return scroll
    }

    private fun toggleLanguagePicker(open: Boolean) {
        if (open) {
            languageOverlay.removeAllViews()
            languageOverlay.addView(buildLanguagePicker())
        }
        setOverlayShown(languageOverlay, open)
    }

    private fun buildLanguagePicker(): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setPadding(insetLeft, insetTop, insetRight, insetBottom)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(edge() + dp(4), dp(20), edge() + dp(4), dp(24))
        }
        column.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(overlayBackButton { toggleLanguagePicker(false); toggleSettings(true) })
                addView(
                    TextView(this@MainActivity).apply {
                        text = t("settings.language")
                        textSize = 22f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Skin.color("#F1F5F9"))
                        setPadding(dp(12), 0, 0, dp(4))
                    },
                )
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

    // ---------------------------------------------------------------- updater

    private fun buildUpdateOverlay(): FrameLayout {
        updateOverlay = FrameLayout(this).apply {
            setBackgroundColor(Skin.color("#F504070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        return updateOverlay
    }

    private fun toggleUpdate(open: Boolean) {
        Diagnostics.event("update ${if (open) "opened" else "closed"}")
        if (open) {
            updateOverlay.removeAllViews()
            updateOverlay.addView(buildUpdateContent())
        }
        setOverlayShown(updateOverlay, open)
        if (open && updateReleases.isEmpty() && !updateLoading) loadReleases()
    }

    private fun renderUpdate() {
        if (!::updateOverlay.isInitialized || updateOverlay.visibility != View.VISIBLE) return
        updateOverlay.removeAllViews()
        updateOverlay.addView(buildUpdateContent())
    }

    private fun buildUpdateContent(): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setPadding(insetLeft, insetTop, insetRight, insetBottom)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(edge() + dp(4), dp(20), edge() + dp(4), dp(24))
        }
        column.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(overlayBackButton { toggleUpdate(false); toggleSettings(true) })
                addView(
                    TextView(this@MainActivity).apply {
                        text = t("settings.update")
                        textSize = 22f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Skin.color("#F1F5F9"))
                        setPadding(dp(12), 0, 0, 0)
                    },
                )
            },
        )
        column.addView(
            TextView(this).apply {
                text = t("update.current") + " v" + AppUpdater.installedVersion(this@MainActivity)
                textSize = 12.5f
                setTextColor(Skin.color("#8B99AD"))
                setPadding(dp(4), dp(8), dp(4), dp(4))
            },
        )
        column.addView(sectionHeader(t("update.stable")))
        column.addView(channelRow(updateClient.stable(updateReleases), t("update.stable")))
        column.addView(sectionHeader(t("update.beta")))
        column.addView(channelRow(updateClient.beta(updateReleases), t("update.beta")))
        if (updateStatus.isNotBlank()) {
            column.addView(
                TextView(this).apply {
                    text = updateStatus
                    textSize = 12.5f
                    setTextColor(Skin.color("#8B99AD"))
                    setPadding(dp(4), dp(12), dp(4), dp(4))
                },
            )
        }
        if (updateMismatch) {
            column.addView(
                makePill(t("update.remove")) {
                    Diagnostics.event("update uninstall requested")
                    runCatching {
                        startActivity(
                            Intent(Intent.ACTION_DELETE, Uri.parse("package:" + packageName)),
                        )
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(12) }
                },
            )
        }
        column.addView(
            makePill(t("retry")) {
                updateReleases = emptyList()
                loadReleases()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(14) }
            },
        )
        column.addView(
            makePill(t("back")) { toggleUpdate(false); toggleSettings(true) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
            },
        )
        scroll.addView(column)
        return scroll
    }

    private fun channelRow(release: AppRelease?, channel: String): LinearLayout {
        if (release == null) return settingsRow(channel, "—") {}
        val detail = release.tag + if (release.prerelease) " · " + t("update.beta") else ""
        val installed = AppUpdater.installedVersion(this)
        // Any difference is offered, so the person can move between stable and beta in both
        // directions; only the build they already run is refused.
        if (sameVersion(release.version, installed)) return settingsRow(detail, "✓") {}
        return settingsRow(detail, t("update.install")) {
            installRelease(release)
        }
    }

    private var pendingUpdateLine: String? = null
    private var latestReleaseTag: String? = null
    private var latestReleaseFallback: String? = null
    private var releaseChangelogs: Map<String, Map<String, String>> = emptyMap()
    private var changelogCacheLoaded = false

    /** Picks the release whose changelog the ticker should walk, following the installed channel. */
    private fun latestReleaseForTicker(releases: List<AppRelease>): AppRelease? {
        val comparator = Comparator<AppRelease> { left, right ->
            com.openxcloud.api.compareVersions(left.version, right.version)
        }
        val installed = runCatching { AppUpdater.installedVersion(this) }.getOrDefault("")
        val installedBeta = installed.contains('-')
        val sameChannel = releases.filter { it.prerelease == installedBeta }.maxWithOrNull(comparator)
        return sameChannel
            ?: releases.filterNot { it.prerelease }.maxWithOrNull(comparator)
            ?: releases.maxWithOrNull(comparator)
    }

    private fun applyLatestRelease(releases: List<AppRelease>) {
        val latest = latestReleaseForTicker(releases) ?: return
        latestReleaseTag = latest.tag
        latestReleaseFallback = latest.changelog.takeIf { it.isNotBlank() }
            ?: latest.notes.takeIf { it.isNotBlank() }
        changelogCacheLoaded = true
        getSharedPreferences("openxcloud_settings", MODE_PRIVATE)
            .edit()
            .putString("latest_release_tag", latestReleaseTag)
            .putString("latest_release_fallback", latestReleaseFallback.orEmpty())
            .apply()
    }

    private fun applyChangelogs(raw: String) {
        val parsed = parseChangelogs(raw)
        if (parsed.isEmpty()) return
        releaseChangelogs = parsed
        changelogCacheLoaded = true
        getSharedPreferences("openxcloud_settings", MODE_PRIVATE)
            .edit()
            .putString("release_changelogs_json", raw)
            .apply()
    }

    private fun currentChangelogLine(): String? {
        val tag = latestReleaseTag?.takeIf { it.isNotBlank() } ?: return null
        val localized = localizedChangelog(tag, settings.language.tag, releaseChangelogs)
        val body = localized?.takeIf { it.isNotBlank() }
            ?: latestReleaseFallback?.takeIf { it.isNotBlank() }
            ?: return tag
        return tag + " • " + body
    }

    /** The latest changelog, the standing line, plus the update alert when there is one to show. */
    private fun refreshTicker() {
        if (!::ticker.isInitialized) return
        if (!changelogCacheLoaded) {
            changelogCacheLoaded = true
            val prefs = getSharedPreferences("openxcloud_settings", MODE_PRIVATE)
            latestReleaseTag = prefs.getString("latest_release_tag", null)?.takeIf { it.isNotBlank() }
            latestReleaseFallback = prefs.getString("latest_release_fallback", null)?.takeIf { it.isNotBlank() }
            val raw = prefs.getString("release_changelogs_json", null)
            if (!raw.isNullOrBlank()) releaseChangelogs = parseChangelogs(raw)
        }
        val lines = mutableListOf<String>()
        currentChangelogLine()?.takeIf { it.isNotBlank() }?.let { lines.add(it) }
        lines.add(t("home.ticker"))
        pendingUpdateLine?.takeIf { it.isNotBlank() }?.let { lines.add(it) }
        ticker.setLines(lines)
    }

    /**
     * One quiet check at launch, so the ticker can say an update exists without the person having
     * to open the update screen first.
     */
    private fun checkForUpdatesSilently() {
        if (updateCheckedSilently) return
        updateCheckedSilently = true
        scope.launch {
            val result = runCatching { updateClient.releases() }
            result.onSuccess { releases ->
                updateReleases = releases
                applyLatestRelease(releases)
                val rawChangelogs = runCatching { updateClient.changelogsJson() }.getOrNull()
                if (!rawChangelogs.isNullOrBlank()) applyChangelogs(rawChangelogs)
                val installed = AppUpdater.installedVersion(this@MainActivity)
                val newer = releases
                    .filter { com.openxcloud.api.isNewer(it.version, installed) }
                    .maxWithOrNull(Comparator { left, right ->
                        com.openxcloud.api.compareVersions(left.version, right.version)
                    })
                pendingUpdateLine = if (newer == null) {
                    null
                } else {
                    Diagnostics.event(
                        "update available: " + newer.tag + if (newer.prerelease) " (beta)" else " (stable)",
                    )
                    if (newer.prerelease) {
                        t("update.tickerBeta").replace("%s", newer.tag)
                    } else {
                        t("update.ticker").replace("%s", newer.tag)
                    }
                }
                refreshTicker()
            }
        }
    }

    private fun loadReleases() {
        if (updateLoading) return
        updateLoading = true
        updateMismatch = false
        updateStatus = t("update.checking")
        renderUpdate()
        scope.launch {
            val result = runCatching { updateClient.releases() }
            updateLoading = false
            result.onSuccess { releases ->
                updateReleases = releases
                applyLatestRelease(releases)
                val rawChangelogs = runCatching { updateClient.changelogsJson() }.getOrNull()
                if (!rawChangelogs.isNullOrBlank()) applyChangelogs(rawChangelogs)
                refreshTicker()
                updateStatus = if (releases.isEmpty()) t("update.empty") else ""
                Diagnostics.event("update check ok releases=" + releases.size)
            }.onFailure { error ->
                updateStatus = t("update.failed") + ": " + (error.message ?: error.javaClass.simpleName)
                Diagnostics.event("update check failed " + (error.message ?: "-"))
            }
            renderUpdate()
        }
    }

    private fun installRelease(release: AppRelease) {
        if (updateBusy) return
        updateBusy = true
        updateMismatch = false
        updateStatus = t("update.downloading") + " 0%"
        renderUpdate()
        scope.launch {
            val result = runCatching {
                AppUpdater.download(this@MainActivity, release) { percent ->
                    runOnUiThread {
                        updateStatus = t("update.downloading") + " " + percent + "%"
                        renderUpdate()
                    }
                }
            }
            updateBusy = false
            result.onSuccess { file ->
                updateStatus = ""
                if (!AppUpdater.isOurPackage(this@MainActivity, file)) {
                    updateStatus = t("update.failed") + ": not a package"
                    Diagnostics.event("update rejected: unreadable package for " + release.tag)
                } else if (!AppUpdater.signatureMatches(this@MainActivity, file)) {
                    updateMismatch = true
                    updateStatus = t("update.mismatch")
                    Diagnostics.event("update blocked: signing key differs for " + release.tag)
                } else if (!AppUpdater.install(this@MainActivity, file)) {
                    updateStatus = t("update.allow")
                }
                Diagnostics.event("update install " + release.tag + " ok=" + (updateStatus.isBlank()))
            }.onFailure { error ->
                updateStatus = t("update.failed") + ": " + (error.message ?: error.javaClass.simpleName)
                Diagnostics.event("update download failed " + (error.message ?: "-"))
            }
            renderUpdate()
        }
    }

    private fun toggleSettings(open: Boolean) {
        Diagnostics.event("settings ${if (open) "opened" else "closed"}")
        if (open) {
            // A rebuild must not move the page: whatever the person was looking at stays under
            // their thumb, so a row that changes what is shown below it does not throw them back to
            // the top of the list.
            val keep = if (settingsOverlay.visibility == View.VISIBLE) settingsScroll?.scrollY ?: 0 else 0
            val focusedTag = (settingsScroll?.findFocus() as? View)?.tag as? String
            settingsOverlay.removeAllViews()
            steppers.clear()
            settingsOverlay.addView(buildSettingsOverlayContent())
            settingsScroll?.let { list ->
                list.post {
                    list.scrollTo(0, keep)
                    val again = focusedTag?.let { tag -> list.findViewWithTag<View>(tag) }
                    if (again != null) {
                        again.requestFocus()
                    } else if (currentFocus == null) {
                        focusFirstIn(list)
                    }
                }
            }
        }
        setOverlayShown(settingsOverlay, open)
    }

    // ---------------------------------------------------------------- app menu

    /** Leaving the app is a decision, not a side effect of pressing B twice. */
    private fun buildExitOverlay(): FrameLayout {
        exitOverlay = FrameLayout(this).apply {
            setBackgroundColor(Skin.color("#EE04070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setPadding(insetLeft, insetTop, insetRight, insetBottom)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(edge(), dp(24), edge(), dp(24))
        }
        val cardWidth = minOf(resources.displayMetrics.widthPixels - 2 * edge() - dp(10), dp(460))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground(focused = false, fill = "#0C121B", strokeColor = "#1F7A3A")
            setPadding(dp(22), dp(22), dp(22), dp(20))
            layoutParams = LinearLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        card.addView(
            TextView(this).apply {
                text = t("exit.title")
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Skin.color("#F1F5F9"))
                gravity = Gravity.CENTER
            },
        )
        card.addView(
            makePill(t("exit.yes")) {
                toggleExitConfirm(false)
                finishAffinity()
            }.apply { layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) } },
        )
        card.addView(
            makePill(t("exit.no")) { toggleExitConfirm(false) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        column.addView(card)
        scroll.addView(column)
        exitOverlay.addView(scroll)
        return exitOverlay
    }

    private fun toggleExitConfirm(open: Boolean) {
        if (open) {
            if (!::exitOverlay.isInitialized) return
            setOverlayShown(exitOverlay, true)
            exitOverlay.post { focusFirstIn(exitOverlay) }
        } else if (::exitOverlay.isInitialized) {
            setOverlayShown(exitOverlay, false)
        }
    }

    private fun buildAppMenuOverlay(): FrameLayout {
        appMenuOverlay = FrameLayout(this).apply {
            setBackgroundColor(Skin.color("#6604070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setOnClickListener { toggleAppMenu(false) }
        }
        return appMenuOverlay
    }

    private fun toggleAppMenu(open: Boolean) {
        if (open) {
            appMenuOverlay.removeAllViews()
            appMenuOverlay.addView(buildAppMenuCard())
        }
        setOverlayShown(appMenuOverlay, open)
    }

    private fun buildAppMenuCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground(focused = true, fill = "#0B121B", strokeColor = "#1F7A3A")
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                minOf(dp(320), resources.displayMetrics.widthPixels - 2 * edge()),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = edge()
                topMargin = dp(60)
            }
        }
        val signedIn = sessionAuth != null
        card.addView(
            menuRow(
                title = if (signedIn) authRepo.gamertag() ?: t("settings.account") else t("signin"),
                subtitle = when {
                    !signedIn -> t("settings.notsigned")
                    launchIds.isNotEmpty() -> "Game Pass Ultimate"
                    else -> t("menu.noPass")
                },
            ) {
                toggleAppMenu(false)
                if (signedIn) toggleSettings(true) else startSignIn()
            },
        )
        card.addView(menuRow(t("menu.launcher")) { openDefaultLauncherSettings() })
        card.addView(menuRow(t("settings")) { toggleAppMenu(false); toggleSettings(true) })
        card.addView(menuRow(t("menu.close")) { closeApp() })
        return card
    }

    private fun menuRow(title: String, subtitle: String? = null, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = cardBackground(focused = false, fill = "#111A26")
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
            focusableCard(this, "#111A26")
            addView(
                TextView(this@MainActivity).apply {
                    text = title
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Skin.color("#E9EFF7"))
                },
            )
            if (!subtitle.isNullOrBlank()) {
                addView(
                    TextView(this@MainActivity).apply {
                        text = subtitle
                        textSize = 11.5f
                        setTextColor(Skin.color("#7C8BA1"))
                        setPadding(0, dp(2), 0, 0)
                    },
                )
            }
            setOnClickListener { onClick() }
        }

    /** The system owns the launcher choice; the best an app can do is open that screen. */
    private fun openDefaultLauncherSettings() {
        toggleAppMenu(false)
        val options = listOf(
            Intent(Settings.ACTION_HOME_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        )
        for (option in options) {
            if (runCatching { startActivity(option) }.isSuccess) return
        }
        Toast.makeText(this, t("menu.launcher"), Toast.LENGTH_LONG).show()
    }

    private fun closeApp() {
        finishAffinity()
        Process.killProcess(Process.myPid())
    }

    // ---------------------------------------------------------------- game menu

    private fun buildGameMenuOverlay(): FrameLayout {
        gameMenuOverlay = FrameLayout(this).apply {
            setBackgroundColor(Skin.color("#8804070C"))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setOnClickListener { hideGameMenu() }
        }
        return gameMenuOverlay
    }

    private fun hideGameMenu() {
        setOverlayShown(gameMenuOverlay, false)
        gameMenuOverlay.removeAllViews()
    }

    private fun showGameMenu(title: CloudTitle) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground(focused = true, fill = "#0B121B", strokeColor = "#1F7A3A")
            setPadding(dp(18), dp(16), dp(18), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                minOf(dp(320), resources.displayMetrics.widthPixels - 2 * edge()),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
        }
        card.addView(
            TextView(this).apply {
                text = title.name
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Skin.color("#F1F5F9"))
                setPadding(0, 0, 0, dp(10))
            },
        )
        card.addView(menuRow(t("play")) { hideGameMenu(); onTitleSelected(title) })
        val isFavorite = title.productId in favoriteIds
        card.addView(
            menuRow(if (isFavorite) t("menu.favRemove") else t("menu.favAdd")) {
                hideGameMenu()
                toggleFavorite(title)
            },
        )
        card.addView(menuRow(t("back")) { hideGameMenu() })
        gameMenuOverlay.removeAllViews()
        gameMenuOverlay.addView(card)
        setOverlayShown(gameMenuOverlay, true)
    }

    // ---------------------------------------------------------------- settings dropdown

    private fun settingsDropdown(
        key: String,
        label: String,
        value: String,
        options: List<Pair<String, String>>,
        selected: String,
        onSelect: (String) -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBackground(focused = false, fill = "#0D141D")
        setPadding(dp(18), dp(15), dp(18), dp(6))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(8) }
        tag = label
        focusableCard(this, "#0D141D")
        isClickable = true
        setOnClickListener {
            expandedSetting = if (expandedSetting == key) null else key
            toggleSettings(true)
        }
        addView(
            LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                addView(
                    TextView(this@MainActivity).apply {
                        text = label
                        textSize = 15f
                        setTextColor(Skin.color("#E6ECF5"))
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        )
                    },
                )
                addView(
                    TextView(this@MainActivity).apply {
                        text = value + if (expandedSetting == key) "  ▴" else "  ▾"
                        textSize = 13f
                        setTextColor(Skin.color("#7BE33A"))
                    },
                )
                setOnClickListener {
                    expandedSetting = if (expandedSetting == key) null else key
                    toggleSettings(true)
                }
            },
        )
        if (expandedSetting == key) {
            options.forEach { (id, optionLabel) ->
                addView(
                    TextView(this@MainActivity).apply {
                        val active = id == selected
                        text = optionLabel
                        textSize = 14f
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        setTextColor(Skin.color(if (active) "#7BE33A" else "#C6D0DC"))
                        tag = label
                        isClickable = true
                        isFocusable = true
                        defaultFocusHighlightEnabled = false
                        setOnFocusChangeListener { v, hasFocus ->
                            v.background = if (hasFocus) {
                                cardBackground(focused = true, fill = "#111A26", radiusDp = 10)
                            } else {
                                null
                            }
                        }
                        setOnClickListener {
                            expandedSetting = null
                            onSelect(id)
                            toggleSettings(true)
                        }
                    },
                )
            }
        }
    }

    private fun buildSettingsOverlayContent(): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setPadding(insetLeft, insetTop, insetRight, insetBottom)
        }
        settingsScroll = scroll
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(edge() + dp(4), dp(20), edge() + dp(4), dp(24))
        }
        column.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(overlayBackButton { toggleSettings(false) })
                addView(
                    TextView(this@MainActivity).apply {
                        text = t("settings")
                        textSize = 22f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Skin.color("#F1F5F9"))
                        setPadding(dp(12), 0, 0, 0)
                    },
                )
            },
        )
        column.addView(sectionHeader(t("settings.account")))
        column.addView(
            settingsRow(
                t("settings.account"),
                if (sessionAuth != null) t("signout") else t("settings.notsigned"),
                iconRes = if (sessionAuth != null) R.drawable.ic_logo else R.drawable.ic_account,
                iconUrl = if (sessionAuth != null) authRepo.gamerpic() else null,
            ) {
                if (sessionAuth != null) {
                    authRepo.clearAuth()
                    libraryCache.clearAccount()
                    sessionAuth = null
                    recentTitles = emptyList()
                    launchIds.clear()
                    entitledKeys = emptySet()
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
        column.addView(sectionHeader(t("settings.system")))
        val sistemaBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (!sistemaVisible) visibility = View.GONE
        }
        var sistemaValue: TextView? = null
        column.addView(
            settingsRow(
                t("settings.system"),
                if (sistemaVisible) t("settings.hide") else t("settings.show"),
                onValueView = { sistemaValue = it },
            ) {
                sistemaVisible = !sistemaVisible
                sistemaBody.visibility = if (sistemaVisible) View.VISIBLE else View.GONE
                sistemaValue?.text = if (sistemaVisible) t("settings.hide") else t("settings.show")
            },
        )
        column.addView(sistemaBody)
            sistemaBody.addView(
                settingsRow(t("settings.update"), "v" + AppUpdater.installedVersion(this)) {
                    toggleSettings(false)
                    toggleUpdate(true)
                },
            )
            sistemaBody.addView(
                settingsDropdown(
                    key = "theme",
                    label = t("settings.theme"),
                    value = t(settings.theme.labelKey),
                    options = AppTheme.entries.map { it.key to t(it.labelKey) },
                    selected = settings.theme.key,
                ) { key ->
                    settings.theme = AppTheme.entries.first { it.key == key }
                    recreate()
                },
            )
            sistemaBody.addView(
                settingsRow(t("settings.language"), settings.language.label) {
                    toggleSettings(false)
                    toggleLanguagePicker(true)
                },
            )
            sistemaBody.addView(
                settingsDropdown(
                    key = "market",
                    label = t("settings.market"),
                    value = marketLabel(),
                    options = listOf("auto", "US", "GB", "PT", "BR", "ES", "FR", "DE", "MX", "IT", "JP", "KR")
                        .map { code -> code to (if (code == "auto") t("settings.region.auto") else code) },
                    selected = settings.market,
                ) { code ->
                    settings.market = code
                    loadCatalogue()
                },
            )
        // On-screen controls: the category stays closed until it is asked for, so the handful of
        // rows a session never needs stays out of the way.
        column.addView(sectionHeader(t("settings.controls")))
        val controlsBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (!controlsVisible) visibility = View.GONE
        }
        var controlsValue: TextView? = null
        column.addView(
            settingsRow(
                t("settings.controls"),
                if (controlsVisible) t("settings.hide") else t("settings.show"),
                onValueView = { controlsValue = it },
            ) {
                controlsVisible = !controlsVisible
                controlsBody.visibility = if (controlsVisible) View.VISIBLE else View.GONE
                controlsValue?.text = if (controlsVisible) t("settings.hide") else t("settings.show")
            },
        )
        column.addView(controlsBody)
            val preset = runCatching { TouchPad.Preset.valueOf(settings.padPreset) }
                .getOrDefault(TouchPad.Preset.XBOX)
            controlsBody.addView(
                settingsDropdown(
                    key = "padPreset",
                    label = t("stream.padPreset"),
                    value = t(preset.labelKey),
                    options = TouchPad.Preset.entries.map { it.name to t(it.labelKey) },
                    selected = preset.name,
                ) { name ->
                    settings.padPreset = name
                    settings.touchPadLayout = ""
                },
            )
            controlsBody.addView(
                settingsDropdown(
                    key = "padSkin",
                    label = t("stream.skin"),
                    value = t(
                        when (settings.padSkin) {
                            "RUNE" -> "stream.skinRune"
                            "GLASS" -> "stream.skinGlassFull"
                            else -> "stream.skinXboxFull"
                        },
                    ),
                    options = listOf(
                        "XBOX" to t("stream.skinXboxFull"),
                        "GLASS" to t("stream.skinGlassFull"),
                        "RUNE" to t("stream.skinRune"),
                    ),
                    selected = settings.padSkin,
                ) { name -> settings.padSkin = name },
            )
            controlsBody.addView(
                settingsDropdown(
                    key = "padShow",
                    label = t("stream.padShow"),
                    value = t(
                        when (settings.padShow) {
                            "AUTO" -> "stream.padShowAuto"
                            "OFF" -> "stream.padShowOff"
                            else -> "stream.padShowAlways"
                        },
                    ),
                    options = listOf(
                        "ALWAYS" to t("stream.padShowAlways"),
                        "AUTO" to t("stream.padShowAuto"),
                        "OFF" to t("stream.padShowOff"),
                    ),
                    selected = settings.padShow,
                ) { mode -> settings.padShow = mode },
            )
            if (settings.padShow == "AUTO") {
                controlsBody.addView(
                    settingsRow(t("stream.padHideAfter"), "${settings.padHideSeconds}s") {
                        val steps = listOf(2, 3, 5, 8, 12, 20)
                        val index = steps.indexOfFirst { it == settings.padHideSeconds }.coerceAtLeast(0)
                        settings.padHideSeconds = steps[(index + 1) % steps.size]
                        toggleSettings(true)
                    },
                )
            }
            controlsBody.addView(
                settingsRow(t("stream.padOpacity"), "${settings.touchPadOpacity}%") {
                    val steps = listOf(10, 20, 30, 45, 60, 80, 90, 100)
                    val index = steps.indexOfFirst { it == settings.touchPadOpacity }.coerceAtLeast(0)
                    settings.touchPadOpacity = steps[(index + 1) % steps.size]
                    toggleSettings(true)
                },
            )
            controlsBody.addView(
                settingsRow(t("stream.padSize"), "${settings.touchPadScale}%") {
                    val steps = listOf(60, 70, 80, 90, 100, 110, 120, 140)
                    val index = steps.indexOfFirst { it == settings.touchPadScale }.coerceAtLeast(0)
                    settings.touchPadScale = steps[(index + 1) % steps.size]
                    toggleSettings(true)
                },
            )
            controlsBody.addView(
                settingsDropdown(
                    key = "padTint",
                    label = t("stream.padTint"),
                    value = "",
                    options = listOf(
                        "green" to t("stream.tintGreen"),
                        "blue" to t("stream.tintBlue"),
                        "amber" to t("stream.tintAmber"),
                        "violet" to t("stream.tintViolet"),
                        "white" to t("stream.tintWhite"),
                    ),
                    selected = when (settings.padTint) {
                        0xFF7BE33A.toInt() -> "green"
                        0xFF4CC2FF.toInt() -> "blue"
                        0xFFF0BE5A.toInt() -> "amber"
                        0xFFC9A6FF.toInt() -> "violet"
                        else -> "white"
                    },
                ) { name ->
                    settings.padTint = when (name) {
                        "green" -> 0xFF7BE33A.toInt()
                        "blue" -> 0xFF4CC2FF.toInt()
                        "amber" -> 0xFFF0BE5A.toInt()
                        "violet" -> 0xFFC9A6FF.toInt()
                        else -> 0xFFF2F6FC.toInt()
                    }
                },
            )

        column.addView(sectionHeader(t("settings.stream")))
        val streamingBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (!streamingVisible) visibility = View.GONE
        }
        var streamingValue: TextView? = null
        column.addView(
            settingsRow(
                t("settings.stream"),
                if (streamingVisible) t("settings.hide") else t("settings.show"),
                onValueView = { streamingValue = it },
            ) {
                streamingVisible = !streamingVisible
                streamingBody.visibility = if (streamingVisible) View.VISIBLE else View.GONE
                streamingValue?.text = if (streamingVisible) t("settings.hide") else t("settings.show")
            },
        )
        column.addView(streamingBody)
            streamingBody.addView(
                settingsDropdown(
                    key = "quality",
                    label = t("settings.quality"),
                    value = settings.quality.label,
                    options = StreamQuality.entries.map { it.name to it.label },
                    selected = settings.quality.name,
                ) { name ->
                    settings.quality = StreamQuality.entries.first { it.name == name }
                },
            )
            streamingBody.addView(
                settingsRow(t("settings.display"), t(settings.fit.labelKey)) {
                    toggleSettings(false)
                    toggleFitPicker(true)
                },
            )
            streamingBody.addView(
                settingsDropdown(
                    key = "renderer",
                    label = t("stream.renderer"),
                    value = if (settings.renderer == "VULKAN") t("stream.rendererVulkan") else t("stream.rendererGl"),
                    options = listOf(
                        "VULKAN" to t("stream.rendererVulkan"),
                        "STANDARD" to t("stream.rendererGl"),
                    ),
                    selected = settings.renderer,
                ) { mode -> settings.renderer = mode },
            )
            streamingBody.addView(
                settingsRow(t("stream.sharpness"), "${settings.videoSharpness}%") {
                    val steps = listOf(0, 25, 50, 75, 100)
                    val index = steps.indexOfFirst { it == settings.videoSharpness }.coerceAtLeast(0)
                    settings.videoSharpness = steps[(index + 1) % steps.size]
                    toggleSettings(true)
                },
            )
            streamingBody.addView(
                settingsRow(t("stream.saturation"), "${settings.videoSaturation}%") {
                    val steps = listOf(80, 100, 115, 130)
                    val index = steps.indexOfFirst { it == settings.videoSaturation }.coerceAtLeast(0)
                    settings.videoSaturation = steps[(index + 1) % steps.size]
                    toggleSettings(true)
                },
            )
            streamingBody.addView(
                settingsRow(t("stream.contrast"), "${settings.videoContrast}%") {
                    val steps = listOf(-10, -5, 0, 5, 10)
                    val index = steps.indexOfFirst { it == settings.videoContrast }.coerceAtLeast(0)
                    settings.videoContrast = steps[(index + 1) % steps.size]
                    toggleSettings(true)
                },
            )
            streamingBody.addView(
                settingsDropdown(
                    key = "region",
                    label = t("settings.region"),
                    value = regionLabel(),
                    options = sessionAuth?.regions?.map { it.baseUri to it.name }.orEmpty(),
                    selected = sessionAuth?.host.orEmpty(),
                ) { baseUri -> selectRegion(baseUri) },
            )
            streamingBody.addView(
                settingsStepper(
                    label = t("settings.serverRegion"),
                    caption = t("settings.regionLabel"),
                    value = serverRegionLabel(),
                    index = SERVER_REGIONS.indexOf(settings.serverRegion).coerceAtLeast(0),
                    count = SERVER_REGIONS.size,
                    key = "serverRegion",
                    onStep = { delta -> stepServerRegion(delta) },
                ),
            )
            streamingBody.addView(
                settingsStepper(
                    label = t("settings.bypass"),
                    caption = t("settings.regionLabel"),
                    value = t(settings.signInCountry.labelKey),
                    index = SignInCountry.entries.indexOf(settings.signInCountry),
                    count = SignInCountry.entries.size,
                    key = "signInCountry",
                    onStep = { delta -> stepSignInCountry(delta) },
                ),
            )
            streamingBody.addView(
                settingsToggle(t("settings.hud"), settings.hudEnabled) {
                    settings.hudEnabled = it
                    toggleSettings(true)
                },
            )
            streamingBody.addView(
                settingsToggle(t("settings.rumble"), settings.rumbleEnabled) {
                    settings.rumbleEnabled = it
                    toggleSettings(true)
                },
            )
            streamingBody.addView(
                settingsRow(t("settings.deadzone"), String.format("%.2f", settings.deadzone)) {
                    val options = listOf(0.04f, 0.06f, 0.10f, 0.14f)
                    val index = options.indexOfFirst { it == settings.deadzone }.coerceAtLeast(0)
                    settings.deadzone = options[(index + 1) % options.size]
                    toggleSettings(true)
                },
            )
        column.addView(sectionHeader(t("settings.diagnostics")))
        val diagnosticsBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (!diagnosticsVisible) visibility = View.GONE
        }
        var diagnosticsValue: TextView? = null
        column.addView(
            settingsRow(
                t("settings.diagnostics"),
                if (diagnosticsVisible) t("settings.hide") else t("settings.show"),
                onValueView = { diagnosticsValue = it },
            ) {
                diagnosticsVisible = !diagnosticsVisible
                diagnosticsBody.visibility = if (diagnosticsVisible) View.VISIBLE else View.GONE
                diagnosticsValue?.text = if (diagnosticsVisible) t("settings.hide") else t("settings.show")
            },
        )
        column.addView(diagnosticsBody)
            diagnosticsBody.addView(
                TextView(this).apply {
                    text = diagnosticsText()
                    textSize = 11.5f
                    setTextColor(Skin.color("#8B99AD"))
                    typeface = android.graphics.Typeface.MONOSPACE
                    setPadding(dp(4), dp(4), dp(4), dp(8))
                },
            )
            diagnosticsBody.addView(
                makePill(t("settings.share")) { shareDiagnostics() }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(8) }
                },
            )
            diagnosticsBody.addView(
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
                text = t("settings.about") + "  ·  v" + AppUpdater.installedVersion(this@MainActivity)
                textSize = 11f
                setTextColor(Skin.color("#57647A"))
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
        appendLine("open-xCloud diagnostics")
        appendLine("time=" + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
            .format(java.util.Date()))
        appendLine("app=" + runCatching {
            val info = packageManager.getPackageInfo(packageName, 0)
            "${info.versionName} (${info.longVersionCode})"
        }.getOrElse { "-" })
        appendLine("device=" + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL +
            " / Android " + android.os.Build.VERSION.RELEASE + " (sdk " + android.os.Build.VERSION.SDK_INT + ")")
        appendLine("screen=" + screenReport())
        appendLine("locale=" + java.util.Locale.getDefault().toLanguageTag() +
            " appLanguage=" + settings.language.tag + " market=" + settings.resolvedMarket())
        appendLine("settings=quality:" + settings.quality.name + " hud:" + settings.hudEnabled +
            " rumble:" + settings.rumbleEnabled + " deadzone:" + settings.deadzone +
            " fit:" + settings.fit.name)
        appendLine("signedIn=" + (sessionAuth != null) + " gamertag=" + (authRepo.gamertag() ?: "-"))
        appendLine("regionHost=" + (sessionAuth?.host ?: "-"))
        appendLine("titleHost=" + api.lastWorkingHost.ifBlank { "-" })
        appendLine("catalogueMarket=" + api.catalogueMarket.ifBlank { "-" } +
            " chosen=" + settings.resolvedMarket())
        appendLine("regions=" + (sessionAuth?.regions?.size ?: 0))
        appendLine("catalog=" + allTitles.size + " accountTitles=" + accountTitleCount +
            " launchIds=" + launchIds.size + " recent=" + recentTitles.size)
        appendLine("timings=catalogue:" + catalogueMillis + "ms account:" + accountMillis + "ms")
        appendLine("authError=" + lastAuthError.ifBlank { "-" })
        appendLine("titlesError=" + lastAccountError.ifBlank { "-" })
        appendLine("entitlementSample=" + api.entitlementSample.ifBlank { "-" })
        appendLine("ownershipSample=" + ownershipSample())
        val crash = com.openxcloud.OpenXCloudApp.last(this@MainActivity)
        appendLine("lastCrash=" + if (crash.isBlank()) "-" else crash.take(1200))
        appendLine("events:")
        Diagnostics.lines().forEach { appendLine("  " + it) }
    }

    /** Everything a screen-fit bug needs: pixels, dp, insets, the cutout and what fit computed. */
    private fun screenReport(): String = buildString {
        val metrics = resources.displayMetrics
        append("px=").append(metrics.widthPixels).append("x").append(metrics.heightPixels)
        append(" dp=").append((metrics.widthPixels / metrics.density).toInt())
        append("x").append((metrics.heightPixels / metrics.density).toInt())
        append(" density=").append("%.2f".format(metrics.density))
        append(" dpi=").append(metrics.densityDpi)
        runCatching {
            val manager = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val maximum = manager.maximumWindowMetrics.bounds
                val current = manager.currentWindowMetrics.bounds
                append(" max=").append(maximum.width()).append("x").append(maximum.height())
                append(" window=").append(current.width()).append("x").append(current.height())
            } else {
                @Suppress("DEPRECATION")
                val size = android.graphics.Point().also { manager.defaultDisplay.getRealSize(it) }
                append(" real=").append(size.x).append("x").append(size.y)
            }
        }
        runCatching {
            val insets = window.decorView.rootWindowInsets
            if (insets != null) {
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
                append(" bars=").append(bars.left).append(',').append(bars.top).append(',')
                    .append(bars.right).append(',').append(bars.bottom)
                append(" cutout=").append(cutout.left).append(',').append(cutout.top).append(',')
                    .append(cutout.right).append(',').append(cutout.bottom)
            }
        }
        append(" fit=").append(settings.fit.name)
        val (boxWidth, boxHeight) = ScreenFit.fitted(metrics.widthPixels, metrics.heightPixels)
        append(" box=").append(boxWidth).append("x").append(boxHeight)
        append(" ui=").append(
            if ((resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
                Configuration.UI_MODE_TYPE_TELEVISION
            ) {
                "tv"
            } else {
                "touch"
            },
        )
    }

    /** A few titles with what the catalogue claimed, so a wrong badge can be traced to its field. */
    private fun ownershipSample(): String {
        if (allTitles.isEmpty()) return "-"
        val blocked = entitlements.blocked()
        val samples = allTitles.asSequence()
            .filter { it.entitlement == false || isOwned(it, entitledKeys) }
            .take(5)
            .map { title ->
                val id = title.productId.take(12)
                "$id(ent=${title.entitlement ?: "?"},lib=${title.inLibrary ?: "?"}," +
                    "launch=${title.productId in launchIds}," +
                    "badged=${isBlocked(title, blocked)})"
            }
            .toList()
        return samples.joinToString(" ")
    }

    private fun shareDiagnostics() {
        val file = runCatching { Diagnostics.export(this, diagnosticsText()) }.getOrNull()
        if (file == null) {
            Toast.makeText(this, t("settings.copied"), Toast.LENGTH_SHORT).show()
            return
        }
        val uri = Diagnostics.shareUri(this, file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "open-xCloud diagnostics")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(send, t("settings.share"))) }
            .onFailure { Toast.makeText(this, file.absolutePath, Toast.LENGTH_LONG).show() }
    }

    /**
     * In the glass skin the library sits behind a frosted pane whenever a surface is open: the
     * overlay itself is a thin film, and everything under it is blurred by the render pipeline.
     */
    /** Every show or hide goes through here, so the frosted backdrop can never be left on. */
    private fun setOverlayShown(overlay: View, visible: Boolean) {
        val wasOpen = overlay.visibility == View.VISIBLE
        overlay.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible && !wasOpen) {
            // The panel a controller just opened takes the focus with it, and the dashboard behind
            // it stops being a target, so a stick push cannot wander under the open panel.
            overlayToReturnTo = currentFocus
            (overlay as? ViewGroup)?.post { focusFirstIn(overlay) }
        } else if (!visible && wasOpen) {
            val back = overlayToReturnTo
            overlayToReturnTo = null
            if (back != null && back.isShown) back.post { back.requestFocus() }
        }
        updateContentFocus()
        refreshBackdropBlur()
    }

    /** Keeps every focusable in the dashboard out of reach while a panel is open over it. */
    private fun updateContentFocus() {
        if (!::content.isInitialized) return
        val anyOpen = openOverlays().any { it.visibility == View.VISIBLE }
        content.descendantFocusability = if (anyOpen) {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BEFORE_DESCENDANTS
        }
    }

    private fun openOverlays(): List<View> = listOfNotNull(
        if (::settingsOverlay.isInitialized) settingsOverlay else null,
        if (::updateOverlay.isInitialized) updateOverlay else null,
        if (::languageOverlay.isInitialized) languageOverlay else null,
        if (::fitOverlay.isInitialized) fitOverlay else null,
        if (::appMenuOverlay.isInitialized) appMenuOverlay else null,
        if (::gameMenuOverlay.isInitialized) gameMenuOverlay else null,
        if (::signInOverlay.isInitialized) signInOverlay else null,
        if (::exitOverlay.isInitialized) exitOverlay else null,
    )

    private fun refreshBackdropBlur() {
        if (!::content.isInitialized || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val anyOpen = openOverlays().any { it.visibility == View.VISIBLE }
        // MIRROR, not CLAMP: clamping repeats the layer's transparent edge and smears a grey
        // halo across the whole backdrop, which is what made the glass look like a flare.
        content.setRenderEffect(
            if (Skin.glass && anyOpen) {
                RenderEffect.createBlurEffect(dp(14).toFloat(), dp(14).toFloat(), Shader.TileMode.MIRROR)
            } else {
                null
            },
        )
    }

    private fun overlayBackButton(onClick: () -> Unit): TextView = TextView(this).apply {
        text = "\u2190"
        textSize = 19f
        gravity = Gravity.CENTER
        setTextColor(Skin.color("#E9EFF7"))
        background = circleBackground(focused = false, fill = "#14203A")
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = false
        defaultFocusHighlightEnabled = false
        setOnFocusChangeListener { v, hasFocus ->
            v.background = circleBackground(focused = hasFocus, fill = "#14203A")
        }
        setOnClickListener { onClick() }
    }

    private fun sectionHeader(label: String): TextView = TextView(this).apply {
        text = label.uppercase()
        textSize = 11f
        letterSpacing = 0.14f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Skin.color("#5F7188"))
        setPadding(dp(6), dp(22), 0, dp(8))
    }

    private fun settingsRow(
        label: String,
        value: String,
        iconRes: Int = 0,
        iconUrl: String? = null,
        onValueView: ((TextView) -> Unit)? = null,
        onClick: () -> Unit,
    ): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBackground(focused = false, fill = "#0D141D")
            setPadding(dp(18), dp(15), dp(18), dp(15))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
            tag = label
            focusableCard(this, "#0D141D")
            if (!iconUrl.isNullOrBlank()) {
                val avatar = android.widget.ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Skin.color("#14203A"))
                    }
                    clipToOutline = true
                    layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                        marginEnd = dp(10)
                    }
                }
                CoverImageLoader.load(scope, avatar, iconUrl)
                addView(avatar)
            } else if (iconRes != 0) {
                addView(
                    android.widget.ImageView(this@MainActivity).apply {
                        setImageResource(iconRes)
                        setColorFilter(Skin.color("#7BE33A"))
                        layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                            marginEnd = dp(10)
                        }
                    },
                )
            }
            addView(
                TextView(this@MainActivity).apply {
                    text = label
                    textSize = 15f
                    setTextColor(Skin.color("#E6ECF5"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = value
                    textSize = 13f
                    setTextColor(Skin.color("#7BE33A"))
                    onValueView?.invoke(this)
                },
            )
            setOnClickListener { onClick() }
        }

    /** A settings category: closed shows only its name, open shows the rows under it. */
    private fun categoryRow(label: String, open: Boolean, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(16), dp(4), dp(8))
            addView(
                TextView(this@MainActivity).apply {
                    text = (if (open) "\u25be  " else "\u25b8  ") + label.uppercase()
                    textSize = 12.5f
                    letterSpacing = 0.08f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Skin.color(if (open) "#7BE33A" else "#8B99AD"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = if (open) t("settings.hide") else t("settings.show")
                    textSize = 11.5f
                    setTextColor(Skin.color("#57647A"))
                },
            )
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** One setting shown as a page: arrows either side, the value in between, dots underneath. */
    /** A stepped row whose value and pips can change without rebuilding the page under it. */
    private inner class Stepper(
        val row: LinearLayout,
        private val valueView: TextView,
        private val dotView: LinearLayout,
    ) {
        fun show(text: String, index: Int, count: Int) {
            valueView.text = text
            fillDots(dotView, index, count)
        }
    }

    private val steppers = HashMap<String, Stepper>()

    private fun settingsStepper(
        label: String,
        caption: String,
        value: String,
        index: Int,
        count: Int,
        key: String? = null,
        onStep: (Int) -> Unit,
    ): LinearLayout {
        val valueView = TextView(this).apply {
            text = value
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Skin.color("#F1F5F9"))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val dotView = dots(index, count)
        val row = LinearLayout(this).apply {
        tag = label
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = cardBackground(focused = false, fill = "#0D141D")
        setPadding(dp(14), dp(10), dp(14), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(6) }

        addView(
            TextView(this@MainActivity).apply {
                text = label
                textSize = 14.5f
                setTextColor(Skin.color("#E6ECF5"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f)
            },
        )
        addView(stepArrow("\u2039") { onStep(-1) })
        addView(
            LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(Skin.corner(10)).toFloat()
                    setColor(Skin.color("#121A2B"))
                    setStroke(dp(1), Skin.color("#334155"))
                }
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f)
                    .apply { leftMargin = dp(6); rightMargin = dp(6) }
                addView(
                    TextView(this@MainActivity).apply {
                        text = caption
                        textSize = 9.5f
                        setTextColor(Skin.color("#7C8BA1"))
                        gravity = Gravity.CENTER
                    },
                )
                addView(valueView)
                addView(dotView)
            },
        )
        addView(stepArrow("\u203a") { onStep(1) })
        }

        if (key != null) steppers[key] = Stepper(row, valueView, dotView)
        return row
    }

    private fun stepArrow(glyph: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = glyph
        textSize = 20f
        gravity = Gravity.CENTER
        setTextColor(Skin.color("#C6D0DC"))
        background = cardBackground(focused = false, fill = "#1A2233", strokeColor = "#334155", radiusDp = 12)
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(44))
        isClickable = true
        focusableCard(this, "#1A2233", "#334155", radiusDp = 12)
        setOnClickListener { onClick() }
    }

    /** The page indicator under a stepped value. */
    private fun dots(index: Int, count: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(4), 0, 0)
        fillDots(this, index, count)
    }

    private fun fillDots(container: LinearLayout, index: Int, count: Int) {
        container.removeAllViews()
        for (i in 0 until count.coerceAtMost(12)) {
            container.addView(
                View(this).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(2).toFloat()
                        setColor(Skin.color(if (i == index) "#7BE33A" else "#334155"))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(8), dp(3)).apply {
                        leftMargin = dp(2)
                        rightMargin = dp(2)
                    }
                },
            )
        }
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
            tag = label
            focusableCard(this, "#0D141D")
            addView(
                TextView(this@MainActivity).apply {
                    text = label
                    textSize = 15f
                    setTextColor(Skin.color("#E6ECF5"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = if (checked) t("on") else t("off")
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (checked) Skin.color("#7BE33A") else Skin.color("#5F7188"))
                },
            )
            setOnClickListener { onChange(!checked) }
        }

    // ---------------------------------------------------------------- catalogue

    private fun loadCatalogue() {
        catalogJob?.cancel()
        catalogJob = scope.launch {
            val started = System.currentTimeMillis()
            if (allTitles.isEmpty()) {
                emptyState.visibility = View.GONE
                refreshLayout.visibility = View.GONE
                headerStatus.text = t("loading")
                paintLink(LinkState.LOADING)
            }
            try {
                val titles = api.fetchPublicCatalog(
                    market = settings.resolvedMarket(),
                    language = settings.resolvedLanguageTag(),
                    fallbackMarkets = settings.catalogueFallbacks(),
                    onPartial = { partial ->
                        runOnUiThread {
                            allTitles = partial
                            showLibrary()
                        }
                    },
                )
                allTitles = titles
                gamePassKeys = titles.map { it.productId.lowercase() }.toSet()
                libraryCache.saveCatalog(catalogueKey(), titles)
                catalogueMillis = System.currentTimeMillis() - started
                Diagnostics.event("catalogue loaded: ${titles.size} titles in ${catalogueMillis}ms")
                paintLink(LinkState.SYNCED)
                showLibrary()
            } catch (e: Exception) {
                headerStatus.text = e.message ?: t("stream.failed")
                Diagnostics.event("catalogue failed: ${e.message}")
                paintLink(LinkState.OFFLINE)
                if (allTitles.isEmpty()) {
                    emptyState.visibility = View.VISIBLE
                    refreshLayout.visibility = View.GONE
                    searchRow.visibility = View.GONE
                }
            }
        }
    }

    /**
     * Pull down on the library to ask Xbox for fresh catalogue and account titles. Existing covers
     * stay on screen while the request runs, so a slow network never blanks the dashboard.
     */
    private fun refreshLibrary() {
        if (refreshJob?.isActive == true) return
        catalogJob?.cancel()
        Diagnostics.event("library refresh requested")
        paintLink(LinkState.LOADING)
        headerStatus.text = t("status.loading")
        refreshLayout.isRefreshing = true
        refreshJob = scope.launch {
            val started = System.currentTimeMillis()
            var accountTitles = libraryCache.account()
            val auth = sessionAuth
            if (auth != null) {
                runCatching { api.fetchTitles(auth.host, auth.gsToken) }
                    .onSuccess { fetched ->
                        accountTitles = fetched
                        libraryCache.saveAccount(fetched)
                        applyAccountTitles(fetched)
                    }
                    .onFailure { Diagnostics.event("refresh account titles failed: ${it.message}") }
            }
            try {
                val titles = api.fetchPublicCatalog(
                    market = settings.resolvedMarket(),
                    language = settings.resolvedLanguageTag(),
                    fallbackMarkets = settings.catalogueFallbacks(),
                    onPartial = { partial ->
                        runOnUiThread {
                            allTitles = mergeTitles(partial, accountTitles)
                            showLibrary()
                        }
                    },
                )
                allTitles = mergeTitles(titles, accountTitles)
                gamePassKeys = titles.map { it.productId.lowercase() }.toSet()
                libraryCache.saveCatalog(catalogueKey(), titles)
                catalogueMillis = System.currentTimeMillis() - started
                Diagnostics.event("library refreshed: ${titles.size} catalogue, ${accountTitles.size} account")
                paintLink(LinkState.SYNCED)
                showLibrary()
            } catch (e: Exception) {
                headerStatus.text = e.message ?: t("stream.failed")
                Diagnostics.event("library refresh failed: ${e.message}")
                paintLink(LinkState.OFFLINE)
                if (allTitles.isEmpty()) {
                    emptyState.visibility = View.VISIBLE
                    refreshLayout.visibility = View.GONE
                    searchRow.visibility = View.GONE
                } else {
                    applyFilter()
                }
            } finally {
                refreshLayout.isRefreshing = false
                refreshJob = null
            }
        }
    }

    /** Account entries come first so their ownership flags survive the public catalogue merge. */
    private fun mergeTitles(
        catalogue: List<CloudTitle>,
        account: List<CloudTitle>,
    ): List<CloudTitle> {
        val byId = LinkedHashMap<String, CloudTitle>()
        account.forEach { byId[it.productId] = it }
        catalogue.forEach { byId.putIfAbsent(it.productId, it) }
        return byId.values.sortedBy { it.name.lowercase() }
    }

    private fun showLibrary() {
        emptyState.visibility = View.GONE
        refreshLayout.visibility = View.VISIBLE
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
        // What the account can start: the catalogue's own flag, a launch that already worked, or
        // a title it has played. Those tiles carry no badge at all.
        val signedIn = sessionAuth != null
        val owned = if (signedIn) {
            entitledKeys + entitlements.owned() +
                recentTitles.map { it.productId.lowercase() } +
                recentTitles.map { it.titleId.lowercase() }
        } else {
            emptySet()
        }
        val blocked = if (signedIn) entitlements.blocked() else emptySet()
        titleAdapter.submit(
            filtered,
            favoriteIds,
            signedIn = signedIn,
            owned = owned,
            gamePass = gamePassKeys,
            blocked = blocked,
        )
        if (signedIn) {
            Diagnostics.event(
                "library ${filtered.size} titles, ${blocked.size} refused, " +
                    "${gamePassKeys.size} on Game Pass",
            )
        }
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

    /** Every id the account can start, lowercased, for tile badges and launch checks. */
    private fun ownedKeys(): Set<String> = buildSet {
        launchIds.forEach { (productId, titleId) ->
            add(productId.lowercase())
            if (titleId.isNotBlank()) add(titleId.lowercase())
        }
    }

    private fun isOwned(title: CloudTitle, owned: Set<String>): Boolean =
        title.productId.lowercase() in owned || title.titleId.lowercase() in owned

    private fun isBlocked(title: CloudTitle, blocked: Set<String>): Boolean =
        title.productId.lowercase() in blocked || title.titleId.lowercase() in blocked


    private fun paintLink(state: LinkState) {
        link = state
        if (!::statusDot.isInitialized) return
        statusDot.setTextColor(
            Skin.color(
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
        LibraryFilterMode.OWNED -> "★"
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
            ?: launchIds.entries.firstOrNull {
                it.key.equals(title.productId, true) || it.value.equals(title.titleId, true)
            }?.value
        if (launchTitleId.isNullOrBlank()) {
            Toast.makeText(
                this,
                if (title.cloudPlayable) t("library.notOwnedBody") else t("library.notCloud"),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val quality = settings.quality
        Diagnostics.event("launching ${title.name} (${launchTitleId}) on ${api.lastWorkingHost.ifBlank { auth.host }}")
        val intent = Intent(this, StreamActivity::class.java).apply {
            putExtra(StreamActivity.EXTRA_PRODUCT_ID, title.productId)
            putExtra(
                StreamActivity.EXTRA_HOST,
                api.lastWorkingHost.takeIf { it.isNotBlank() } ?: auth.host,
            )
            putExtra(
                StreamActivity.EXTRA_FALLBACK_HOST,
                auth.regions.firstOrNull { it.isDefault }?.baseUri.orEmpty(),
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
        val signedIn = sessionAuth != null
        val pic = if (signedIn) authRepo.gamerpic() else null
        if (signedIn && !pic.isNullOrBlank()) {
            // Their own Xbox gamerpic, cropped into the button's circle.
            accountBtn.clearColorFilter()
            accountBtn.scaleType = ImageView.ScaleType.CENTER_CROP
            accountBtn.setPadding(0, 0, 0, 0)
            accountBtn.setImageDrawable(null)
            accountBtn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Skin.color("#14203A"))
                setStroke(dp(1), Skin.color("#334155"))
            }
            accountBtn.clipToOutline = true
            CoverImageLoader.load(scope, accountBtn, pic)
            return
        }
        accountBtn.foreground = null
        accountBtn.clipToOutline = true
        accountBtn.background = circleBackground(focused = accountBtn.hasFocus(), fill = "#14203A")
        accountBtn.scaleType = ImageView.ScaleType.CENTER_INSIDE
        accountBtn.setPadding(dp(11), dp(11), dp(11), dp(11))
        // Signed in without a picture yet: the Xbox mark. Signed out: who are you.
        accountBtn.setImageResource(if (signedIn) R.drawable.ic_logo else R.drawable.ic_account)
        accountBtn.setColorFilter(Skin.color(if (signedIn) "#7BE33A" else "#EEF3F5"))
    }

    private fun silentSignIn() {
        if (!authRepo.hasSavedRefreshToken()) return
        authJob?.cancel()
        authJob = scope.launch {
            headerStatus.text = t("status.silent")
            val started = System.currentTimeMillis()
            Diagnostics.event("silent sign-in started")
            try {
                val auth = authRepo.refreshAndLogin()
                Diagnostics.event("silent sign-in finished in ${System.currentTimeMillis() - started}ms on ${auth.host}")
                onAuthenticated(auth)
            } catch (e: Exception) {
                Diagnostics.event("silent sign-in failed: ${e.message}")
                headerStatus.text = t("status.notsigned")
            }
        }
    }

    private fun startSignIn() {
        authJob?.cancel()
        setOverlayShown(signInOverlay, true)
        authCodeText.text = "········"
        authStatusText.text = t("signin.contacting")
        authRetryBtn.visibility = View.GONE
        Diagnostics.event("device code sign-in started")
        authJob = scope.launch {
            try {
                val dc = authRepo.startDeviceCodeAuth()
                pendingDeviceCode = dc
                authCodeText.text = dc.userCode
                authStatusText.text = t("signin.waiting")
                val auth = authRepo.pollDeviceCodeAndLogin(dc)
                authStatusText.text = t("signin.approved")
                setOverlayShown(signInOverlay, false)
                Diagnostics.event("device code approved, session on ${auth.host}")
                onAuthenticated(auth)
            } catch (e: Exception) {
                lastAuthError = e.message.orEmpty()
                Diagnostics.event("device code sign-in failed: ${e.message}")
                authStatusText.text = "${t("signin.failed")}\n${lastAuthError}"
                headerStatus.text = t("signin.failed") + " " + lastAuthError.take(50)
                authRetryBtn.visibility = View.VISIBLE
                pendingDeviceCode = null
            }
        }
    }

    private suspend fun onAuthenticated(auth: XCloudSessionAuth) {
        sessionAuth = auth
        runCatching { updateAccountButton() }
        if (authRepo.gamertag() == null) runCatching { authRepo.resolveGamertag() }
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
        val started = System.currentTimeMillis()
        Diagnostics.event("account sync started on ${auth.host}")
        runCatching { api.fetchTitles(auth.host, auth.gsToken) }
            .onSuccess { accountTitles ->
                accountMillis = System.currentTimeMillis() - started
                Diagnostics.event("account library: ${accountTitles.size} titles in ${accountMillis}ms")
                libraryCache.saveAccount(accountTitles)
                applyAccountTitles(accountTitles)
                if (accountTitles.isNotEmpty()) {
                    allTitles = mergeTitles(allTitles, accountTitles)
                }
                paintLink(LinkState.SYNCED)
            }
            .onFailure { failure ->
                lastAccountError = failure.message.orEmpty()
                Diagnostics.event("account sync failed: ${failure.message}")
                paintLink(LinkState.OFFLINE)
            }
        if (allTitles.isEmpty()) loadCatalogue() else applyFilter()
    }

    private fun applyAccountTitles(titles: List<CloudTitle>) {
        accountTitleCount = titles.size
        val recents = mutableListOf<CloudTitle>()
        val entitled = mutableSetOf<String>()
        var flagged = 0
        titles.forEach { candidate ->
            launchIds[candidate.productId] = candidate.titleId
            if (candidate.isRecent) recents.add(candidate)
            // Owned means either the entitlement flag says yes or the title sits in the library.
            if (candidate.entitlement == true || candidate.inLibrary == true) {
                flagged++
                entitled.add(candidate.productId.lowercase())
                if (candidate.titleId.isNotBlank()) entitled.add(candidate.titleId.lowercase())
            }
        }
        // Only trust the flag when the service actually answered for some of the catalogue.
        entitledKeys = if (flagged > 0) entitled else emptySet()
        Diagnostics.event(
            "entitlements: $flagged of ${titles.size} titles flagged, " +
                "${titles.count { it.entitlement == null }} unknown",
        )
        recentTitles = recents
    }

    private fun openLoginPage() {
        val uri = pendingDeviceCode?.verificationUri?.takeIf { it.isNotBlank() }
            ?: "https://www.microsoft.com/link"
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
            .onFailure { Toast.makeText(this, t("signin.nobrowser"), Toast.LENGTH_SHORT).show() }
    }

    private fun copyCode() {
        val code = pendingDeviceCode?.userCode ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Xbox sign-in code", code))
        Toast.makeText(this, t("signin.copied"), Toast.LENGTH_SHORT).show()
    }

    private fun selectRegion(baseUri: String) {
        val auth = sessionAuth ?: return
        settings.regionHost = baseUri
        authRepo.setPreferredRegionHost(baseUri)
        sessionAuth = auth.copy(host = baseUri)
        Diagnostics.event("region selected: $baseUri")
        updateAccountButton()
        applyFilter()
    }

    private fun stepSignInCountry(delta: Int) {
        val entries = SignInCountry.entries
        val index = entries.indexOf(settings.signInCountry).coerceAtLeast(0)
        settings.signInCountry = entries[(index + delta).mod(entries.size)]
        Diagnostics.event("sign-in country: " + settings.signInCountry.name.lowercase())
        steppers["signInCountry"]?.show(
            t(settings.signInCountry.labelKey),
            entries.indexOf(settings.signInCountry),
            entries.size,
        )
        Toast.makeText(this, t("settings.bypassHint"), Toast.LENGTH_SHORT).show()
    }

    private fun stepServerRegion(delta: Int) {
        val index = SERVER_REGIONS.indexOf(settings.serverRegion).coerceAtLeast(0)
        val next = (index + delta).mod(SERVER_REGIONS.size)
        settings.serverRegion = SERVER_REGIONS[next]
        api.preferredRegion = settings.serverRegion
        Diagnostics.event("server region: " + settings.serverRegion.ifBlank { "automatic" })
        steppers["serverRegion"]?.show(serverRegionLabel(), next, SERVER_REGIONS.size)
        Toast.makeText(this, t("settings.serverRegionHint"), Toast.LENGTH_SHORT).show()
    }

    private fun serverRegionLabel(): String {
        if (settings.serverRegion.isBlank()) return t("settings.region.auto")
        val index = SERVER_REGIONS.indexOf(settings.serverRegion)
        return if (index >= 0) t(SERVER_REGION_NAMES[index]) else settings.serverRegion.uppercase()
    }

    private fun regionLabel(): String = sessionAuth?.regions
        ?.firstOrNull { it.baseUri == sessionAuth?.host }?.name
        ?: t("settings.region.auto")

    private fun marketLabel(): String {
        val chosen = if (settings.market == "auto") settings.resolvedMarket() else settings.market
        val served = api.catalogueMarket
        // A storefront with no cloud catalogue says so here, instead of leaving the library empty
        // with no way to tell why.
        if (served.isNotBlank() && !served.equals(chosen, ignoreCase = true)) {
            return "${t("settings.region.auto")} ($chosen → $served)"
        }
        return if (settings.market == "auto") t("settings.region.auto") + " (" + chosen + ")" else chosen
    }

    // ---------------------------------------------------------------- drawing helpers

    private fun makePill(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        minWidth = 0
        minHeight = 0
        stateListAnimator = null
        defaultFocusHighlightEnabled = false
        setTextColor(Skin.color("#E9EFF7"))
        background = cardBackground(focused = false, fill = "#111A26", radiusDp = 20)
        setPadding(dp(16), dp(9), dp(16), dp(9))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = dp(6) }
        setOnFocusChangeListener { v, hasFocus ->
            v.background = cardBackground(focused = hasFocus, fill = "#111A26", radiusDp = 20)
        }
        setOnClickListener { onClick() }
    }

    /**
     * Makes a shell control reachable with a controller and shows where the focus is with a crisp
     * rounded border — never Android's rectangular default focus highlight.
     */
    private fun focusableCard(
        view: View,
        fill: String,
        strokeColor: String = "#1B2431",
        radiusDp: Int = 14,
    ) {
        view.isFocusable = true
        view.isFocusableInTouchMode = false
        view.defaultFocusHighlightEnabled = false
        view.setOnFocusChangeListener { v, hasFocus ->
            v.background = cardBackground(
                focused = hasFocus,
                fill = fill,
                strokeColor = strokeColor,
                radiusDp = radiusDp,
            )
            if (hasFocus) {
                (v.parent as? ViewGroup)?.requestChildRectangleOnScreen(
                    v,
                    Rect(0, 0, v.width, v.height),
                    true,
                )
            }
        }
    }

    /** Focus the first thing a controller can reach inside [group]. */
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

    /**
     * The first press of a controller has to start somewhere: without a focused view Android has
     * nothing to move from, so the grid (or the open panel) is given the focus first.
     */
    private fun ensureFocus() {
        if (currentFocus != null) return
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
            if (focusFirstIn(settingsScroll)) return
        }
        val first = (grid.layoutManager as? GridLayoutManager)?.findViewByPosition(0)
        if (first != null && first.requestFocus()) return
        focusFirstIn(window.decorView as? ViewGroup)
    }

    /**
     * Moves the focus one step. A stick is not a D-pad, and a key event handed to the window does
     * not walk a list by itself, so the focus search is asked directly — the same one a D-pad uses.
     */
    private fun moveFocus(direction: Int) {
        val from = currentFocus
        if (from == null) {
            ensureFocus()
            return
        }
        val panel = openOverlays().firstOrNull { it.visibility == View.VISIBLE } as? ViewGroup
        if (panel != null) {
            // Android's own search gives up at the edges of nested groups, which left the back and
            // close controls unreachable; the nearest control in that direction always is one.
            val next = nearestInDirection(panel, from, direction) ?: return
            if (!next.requestFocus(direction)) next.requestFocusFromTouch()
            next.requestRectangleOnScreen(Rect(0, 0, next.width, next.height), false)
            return
        }
        val next = from.focusSearch(direction) ?: return
        if (next === from) return
        if (!next.requestFocus(direction)) next.requestFocusFromTouch()
        next.requestRectangleOnScreen(Rect(0, 0, next.width, next.height), false)
    }

    /** Every control a controller can land on inside [group], in layout order. */
    private fun collectFocusables(group: ViewGroup, out: MutableList<View> = mutableListOf()): List<View> {
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            if (child.isFocusable && child.isEnabled && child.isShown) out.add(child)
            if (child is ViewGroup) collectFocusables(child, out)
        }
        return out
    }

    /**
     * Where a view actually sits, even when it is scrolled out of its parent: the rect of a row that
     * is one screen below has to be known, or the focus could never walk down to it.
     */
    private fun screenRect(view: View): Rect {
        val point = IntArray(2)
        view.getLocationOnScreen(point)
        return Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
    }

    /** The control closest to [from] in [direction], measured on screen rather than in the tree. */
    private fun nearestInDirection(panel: ViewGroup, from: View, direction: Int): View? {
        val here = screenRect(from)
        val there = Rect()
        var best: View? = null
        var bestScore = Int.MAX_VALUE
        for (candidate in collectFocusables(panel)) {
            if (candidate === from) continue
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
            // Straight ahead wins over a diagonal neighbour, and a column stays a column: a
            // control that lines up with this one always beats one that is only closer as the crow
            // flies, which is what sent the focus from the back arrow to the close pill at the foot.
            val horizontal = direction == View.FOCUS_UP || direction == View.FOCUS_DOWN
            val overlap = if (horizontal) {
                minOf(here.right, there.right) - maxOf(here.left, there.left)
            } else {
                minOf(here.bottom, there.bottom) - maxOf(here.top, there.top)
            }
            val lined = if (overlap > 0) 0 else LINED_UP_PENALTY
            val score = lined + along * 100 + aside
            if (score < bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }

    /**
     * A gamepad A is DPAD_CENTER and B is Back on most controllers, but not all of them report
     * their buttons that way, so the two that matter are mapped by hand. Everything else (the D-pad
     * and the stick) already walks the focus, and Enter already presses whatever is focused.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The legend under the grid is the controller map, so the pad reaches the same things a
        // thumb does: X searches, Y opens the settings, and the shoulders walk the tabs.
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BUTTON_X -> { toggleSearch(); return true }
                KeyEvent.KEYCODE_BUTTON_Y -> { toggleSettings(true); return true }
                KeyEvent.KEYCODE_BUTTON_L1 -> { cycleTab(-1); return true }
                KeyEvent.KEYCODE_BUTTON_R1 -> { cycleTab(1); return true }
            }
        }
        val mapped = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_DPAD_CENTER
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BACK
            KeyEvent.KEYCODE_BUTTON_START -> KeyEvent.KEYCODE_MENU
            else -> event.keyCode
        }
        if (mapped != event.keyCode) {
            val translated = KeyEvent(
                event.downTime,
                event.eventTime,
                event.action,
                mapped,
                0,
                event.metaState,
                event.deviceId,
                event.scanCode,
            )
            if (event.action == KeyEvent.ACTION_DOWN && mapped == KeyEvent.KEYCODE_MENU) {
                toggleSettings(true)
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN && mapped == KeyEvent.KEYCODE_BACK) {
                onBackPressedDispatcher.onBackPressed()
                return true
            }
            return super.dispatchKeyEvent(translated)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            toggleSettings(true)
            return true
        }
        // In a panel the platform's own walk only reaches what is already on screen, which left the
        // D-pad circling the visible back button. The same screen-space search the stick uses walks
        // the whole panel, off-screen rows included.
        if (event.action == KeyEvent.ACTION_DOWN) {
            val direction = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                else -> 0
            }
            if (direction != 0 && openOverlays().any { it.visibility == View.VISIBLE }) {
                moveFocus(direction)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** A left stick is not a D-pad, so its push is turned into one direction key per movement. */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val fromPad = event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
        if (fromPad && event.action == MotionEvent.ACTION_MOVE) {
            val typing = currentFocus is EditText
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
                if (direction != 0 && !typing) moveFocus(direction)
            }
            if (direction != 0) return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun circleBackground(
        focused: Boolean,
        fill: String = "#14203A",
        strokeColor: String = "#334155",
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Skin.color(if (focused) "#14261A" else fill))
        setStroke(dp(if (focused) 2 else 1), Skin.color(if (focused) "#7BE33A" else strokeColor))
    }

    private fun cardBackground(
        focused: Boolean,
        fill: String = "#0F151F",
        strokeColor: String = "#1B2431",
        radiusDp: Int = 14,
    ): GradientDrawable = GradientDrawable().apply {
        val r = dp(if (radiusDp >= 18) radiusDp else Skin.corner(radiusDp)).toFloat()
        cornerRadius = r
        if (Skin.glass) {
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            colors = intArrayOf(
                Skin.color(if (focused) "#14261A" else fill),
                Skin.color(if (focused) "#0D1420" else "#0F151F"),
            )
        } else {
            setColor(Skin.color(if (focused) "#14261A" else fill))
        }
        setStroke(dp(if (focused) 2 else 1), Skin.color(if (focused) "#7BE33A" else strokeColor))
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
        private val onLongPress: (CloudTitle) -> Unit,
    ) : RecyclerView.Adapter<TitleAdapter.VH>() {

        private var items: List<CloudTitle> = emptyList()
        private var favs: Set<String> = emptySet()
        private var signedIn: Boolean = false
        private var owned: Set<String> = emptySet()
        private var gamePass: Set<String> = emptySet()
        private var blocked: Set<String> = emptySet()

        fun titleAt(position: Int): CloudTitle? =
            if (position in 0 until items.size) items[position] else null

        fun submit(
            list: List<CloudTitle>,
            favorites: Set<String>,
            signedIn: Boolean,
            owned: Set<String>,
            gamePass: Set<String>,
            blocked: Set<String>,
        ) {
            items = list
            favs = favorites
            this.signedIn = signedIn
            this.owned = owned
            this.gamePass = gamePass
            this.blocked = blocked
            notifyDataSetChanged()
        }

        override fun onViewRecycled(holder: VH) {
            holder.frame.lit = false
            holder.card.animate().cancel()
            holder.card.scaleX = 1f
            holder.card.scaleY = 1f
            holder.card.translationZ = 0f
            super.onViewRecycled(holder)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val widthPx = resources.displayMetrics.widthPixels - 2 * edge() - 2 * gridSpanCount() * dp(5)
            val cardWidth = (widthPx / gridSpanCount()).coerceAtLeast(dp(90))
            val glowInset = dp(8)

            // Outer wrapper holds dedicated room around the cover so the dark gap, outer ring,
            // and soft Space UI halo never clip against the cover's rounded outline.
            val card = FrameLayout(parent.context).apply {
                background = null
                clipChildren = false
                clipToPadding = false
                clipToOutline = false
                isFocusable = true
                isFocusableInTouchMode = false
                defaultFocusHighlightEnabled = false
                isClickable = true
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    cardWidth + glowInset * 2,
                ).apply { setMargins(dp(1), dp(2), dp(1), dp(4)) }
            }

            val cover = FrameLayout(parent.context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Skin.color("#0D1420"))
                }
                clipToOutline = true
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ).apply { setMargins(glowInset, glowInset, glowInset, glowInset) }
            }
            card.addView(cover)

            val img = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Skin.color("#0B111C"))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            cover.addView(img)

            val caption = TextView(parent.context).apply {
                textSize = 12f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(null, Typeface.BOLD)
                letterSpacing = 0.02f
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x00070C14, 0xB8070C14.toInt(), 0xEC070C14.toInt()),
                )
                setTextColor(Skin.color("#F5F8FC"))
                setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), 0xCC000000.toInt())
                setPadding(dp(9), dp(18), dp(9), dp(8))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM,
                )
            }
            cover.addView(caption)

            // A watermark, not another row: the cover itself says the account cannot start it.
            val badge = TextView(parent.context).apply {
                text = t("library.notOwned")
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                letterSpacing = 0.06f
                isAllCaps = true
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(0xCC070C14.toInt())
                    setStroke(dp(1), 0x4DFFFFFF)
                }
                setPadding(dp(7), dp(3), dp(7), dp(3))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START,
                ).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
                visibility = View.GONE
            }
            cover.addView(badge)

            // Space UI double-ring selection glow spanning the wrapper's full bounds.
            val frame = NeonFrame(parent.context).apply {
                coverInsetDp = 8f
                coverRadiusDp = 12f
                gapDp = 3.8f
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            card.addView(frame)

            return VH(card, img, caption, badge, frame)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val isFav = item.productId in favs
            holder.label.text = if (isFav) "★ ${item.name}" else item.name
            // Signed in, a tile with no session title id is a catalogue entry you cannot start on
            // this account: keep it visible but quiet.
            val state = when {
                !signedIn -> BadgeState.NONE
                isBlocked(item, blocked) -> BadgeState.REFUSED
                isOwned(item, owned) -> BadgeState.NONE
                isOwned(item, gamePass) -> BadgeState.GAME_PASS
                else -> BadgeState.BUY
            }
            holder.card.alpha = if (state == BadgeState.REFUSED) 0.55f else 1f
            holder.badge.visibility = if (state == BadgeState.NONE) View.GONE else View.VISIBLE
            holder.badge.text = when (state) {
                BadgeState.REFUSED -> t("library.notOwned")
                BadgeState.GAME_PASS -> t("library.gamePass")
                BadgeState.BUY -> t("library.buy")
                BadgeState.NONE -> ""
            }
            holder.badge.background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(0xCC070C14.toInt())
                setStroke(
                    dp(1),
                    if (state == BadgeState.GAME_PASS) 0x999BE870.toInt() else 0x4DFFFFFF,
                )
            }
            holder.badge.setTextColor(
                if (state == BadgeState.GAME_PASS) 0xFF9BE870.toInt() else Color.WHITE,
            )
            CoverImageLoader.load(scope, holder.image, item.imageUrl)

            val initiallyFocused = holder.card.hasFocus()
            holder.frame.lit = initiallyFocused
            holder.card.scaleX = if (initiallyFocused) 1.055f else 1f
            holder.card.scaleY = if (initiallyFocused) 1.055f else 1f
            holder.card.translationZ = if (initiallyFocused) dp(10).toFloat() else 0f

            holder.card.setOnFocusChangeListener { _, hasFocus ->
                holder.frame.lit = hasFocus
                holder.card.translationZ = if (hasFocus) dp(10).toFloat() else 0f
                holder.card.animate()
                    .scaleX(if (hasFocus) 1.055f else 1f)
                    .scaleY(if (hasFocus) 1.055f else 1f)
                    .setDuration(150L)
                    .start()
                holder.label.setTextColor(Skin.color(if (hasFocus) "#FFFFFF" else "#EEF3F9"))
                if (hasFocus) {
                    grid.requestChildRectangleOnScreen(
                        holder.card,
                        Rect(0, 0, holder.card.width, holder.card.height),
                        true,
                    )
                }
            }
            holder.card.setOnClickListener { onSelect(item) }
            holder.card.setOnLongClickListener {
                onLongPress(item)
                true
            }
            holder.card.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_BUTTON_Y || keyCode == KeyEvent.KEYCODE_MENU)
                ) {
                    onLongPress(item)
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
            val badge: TextView,
            val frame: NeonFrame,
        ) : RecyclerView.ViewHolder(card)
    }
}
