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
import android.widget.HorizontalScrollView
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
 * Ultra-lightweight native Android TV launcher & Device Code login UI (zero WebView).
 * Includes instant search, persistent Favorites (toggle with Y button or long-press),
 * resolution/bitrate toggle, and region selector.
 */
class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var authRepo: AuthRepository
    private lateinit var favoritesStore: FavoritesStore
    private val api = XCloudApiClient()

    private var sessionAuth: XCloudSessionAuth? = null
    private var allTitles: List<CloudTitle> = emptyList()
    private var favoriteIds: Set<String> = emptySet()
    private var filterMode: LibraryFilterMode = LibraryFilterMode.ALL
    private var searchQuery: String = ""
    private var use1080p: Boolean = true // Default 1080p60 @ 12 Mbps; toggleable to 720p60 @ 8 Mbps
    private var authJob: Job? = null

    private lateinit var rootLayout: LinearLayout
    private lateinit var headerStatus: TextView
    private lateinit var resToggleBtn: Button
    private lateinit var regionToggleBtn: Button
    private lateinit var signOutBtn: Button
    private lateinit var searchBarRow: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var clearSearchBtn: Button
    private lateinit var filterModeBtn: Button
    private lateinit var authPanel: LinearLayout
    private lateinit var authCodeText: TextView
    private lateinit var authHintText: TextView
    private lateinit var authStatusText: TextView
    private lateinit var authButtonsRow: LinearLayout
    private lateinit var authRetryBtn: Button
    private var pendingDeviceCode: DeviceCodeResponse? = null
    private lateinit var emptyState: LinearLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var footerHint: TextView

    private val titleAdapter = TitleAdapter(
        onSelect = { title -> launchGame(title) },
        onToggleFavorite = { title -> toggleFavorite(title) },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authRepo = AuthRepository(this)
        favoritesStore = FavoritesStore(this)
        favoriteIds = favoritesStore.getAll()
        buildUi()
        startAuthFlow(interactive = false)
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun buildUi() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F1117"))
            setPadding(edgePadding(), dp(16), edgePadding(), dp(12))
        }

        // Top dark-glass header bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#141923"))
                setStroke(dp(1), Color.parseColor("#1F2937"))
            }
            setPadding(dp(18), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }

        val appTitle = TextView(this).apply {
            text = "●  XboxONE"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#10B981"))
        }
        topBar.addView(appTitle)

        headerStatus = TextView(this).apply {
            text = "   Initializing..."
            textSize = 13.5f
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            minWidth = dp(150)
        }
        topBar.addView(headerStatus)

        resToggleBtn = makeTopButton("1080p • 12M") {
            use1080p = !use1080p
            resToggleBtn.text = if (use1080p) "1080p • 12M" else "720p • 8M"
        }
        topBar.addView(resToggleBtn)

        regionToggleBtn = makeTopButton("Region: Auto") {
            cycleRegion()
        }
        topBar.addView(regionToggleBtn)

        signOutBtn = makeTopButton("Sign in") {
            if (sessionAuth != null) {
                authRepo.clearAuth()
                sessionAuth = null
                allTitles = emptyList()
                titleAdapter.submit(emptyList(), favoriteIds)
                showSignedOutDashboard()
            } else {
                startAuthFlow()
            }
        }
        topBar.addView(signOutBtn)

        rootLayout.addView(
            HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(topBar)
            },
        )

        // Search + Filter row
        searchBarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
            visibility = View.GONE
        }

        searchInput = EditText(this).apply {
            hint = "Search playable games..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = makeCardBg(focused = false, accent = "#141923")
            setPadding(dp(16), dp(9), dp(16), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnFocusChangeListener { v, hasFocus ->
                v.background = makeCardBg(focused = hasFocus, accent = "#141923")
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    clearSearchBtn.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                    applyLibraryFilter(keepFocus = false)
                }
            })
        }
        searchBarRow.addView(searchInput)

        clearSearchBtn = makeTopButton("Clear") {
            searchInput.setText("")
            searchInput.requestFocus()
        }.apply {
            visibility = View.GONE
        }
        searchBarRow.addView(clearSearchBtn)

        filterModeBtn = makeTopButton(filterMode.label) {
            filterMode = filterMode.next()
            filterModeBtn.text = filterMode.label
            applyLibraryFilter(keepFocus = false)
        }
        searchBarRow.addView(filterModeBtn)

        rootLayout.addView(searchBarRow)

        // Device Code Auth Panel: centred card, scrollable on short screens, copy + open buttons
        authPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            visibility = View.GONE
        }
        val authScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val authCardWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val cardWidth = minOf(
            resources.displayMetrics.widthPixels - 2 * edgePadding(),
            dp(560),
        )
        val authCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#141923"))
                setStroke(dp(1), Color.parseColor("#10B981"))
            }
            setPadding(dp(24), dp(24), dp(24), dp(24))
            layoutParams = LinearLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        authHintText = TextView(this).apply {
            text = "Sign in with your Microsoft account:\n1. Tap Open login page\n2. Enter the code on that page\n3. Come back to this app"
            textSize = 15f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
        }
        authCodeText = TextView(this).apply {
            text = "--------"
            textSize = 40f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#34D399"))
            setPadding(0, dp(16), 0, dp(10))
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
        }
        authStatusText = TextView(this).apply {
            text = ""
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
        }
        authButtonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        val authOpenBtn = makeTopButton("Open login page") { openLoginPage() }
        val authCopyBtn = makeTopButton("Copy code") { copyCode() }
        authRetryBtn = makeTopButton("New code") { startAuthFlow() }.apply {
            visibility = View.GONE
        }
        authButtonsRow.addView(authOpenBtn)
        authButtonsRow.addView(authCopyBtn)
        authButtonsRow.addView(authRetryBtn)

        authCard.addView(authHintText)
        authCard.addView(authCodeText)
        authCard.addView(authStatusText)
        authCard.addView(authButtonsRow)
        authCardWrap.addView(authCard)
        authScroll.addView(authCardWrap)
        authPanel.addView(authScroll)
        rootLayout.addView(authPanel)

        // Signed-out dashboard: the app opens here, and the profile button starts sign-in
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
                    text = "Your cloud library lives here"
                    textSize = 20f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#F1F5F9"))
                    gravity = Gravity.CENTER
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = "Sign in with your Microsoft account to load the games your subscription includes."
                    textSize = 14f
                    setTextColor(Color.parseColor("#94A3B8"))
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(8), dp(8), dp(4))
                },
            )
            addView(
                makeTopButton("Sign in with Microsoft") { startAuthFlow() }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(12) }
                },
            )
        }
        rootLayout.addView(emptyState)

        // Game Grid
        recyclerView = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, gridSpanCount())
            adapter = titleAdapter
            itemAnimator = null // Avoid focus jumps & extra frames on 32-bit ARM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            visibility = View.GONE
        }
        rootLayout.addView(recyclerView)

        footerHint = TextView(this).apply {
            text = "A: Play   •   Y / Menu: Toggle Favorite ♥   •   In-game View+Menu: Overlay & Stats HUD"
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        rootLayout.addView(footerHint)

        setContentView(rootLayout)
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(
                edgePadding() + bars.left,
                dp(16) + bars.top,
                edgePadding() + bars.right,
                dp(12) + bars.bottom,
            )
            insets
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (recyclerView.layoutManager as? GridLayoutManager)?.spanCount = gridSpanCount()
    }

    /** Phone portrait gets two columns, a tablet or a TV gets more. */
    private fun gridSpanCount(): Int {
        val metrics = resources.displayMetrics
        val widthDp = metrics.widthPixels / metrics.density
        val cardDp = if (widthDp < 600) 150 else 190
        return (widthDp / cardDp).toInt().coerceIn(2, 6)
    }

    private fun edgePadding(): Int {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        return if (widthDp < 600) dp(14) else dp(32)
    }

    private fun openLoginPage() {
        val uri = pendingDeviceCode?.verificationUri?.takeIf { it.isNotBlank() }
            ?: "https://microsoft.com/devicelogin"
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
            .onFailure { Toast.makeText(this, "No browser could open $uri", Toast.LENGTH_SHORT).show() }
    }

    private fun copyCode() {
        val code = pendingDeviceCode?.userCode ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Xbox sign-in code", code))
        Toast.makeText(this, "Code copied", Toast.LENGTH_SHORT).show()
    }

    private fun startAuthFlow(interactive: Boolean = true) {
        authJob?.cancel()
        authJob = scope.launch {
            recyclerView.visibility = View.GONE
            searchBarRow.visibility = View.GONE
            footerHint.visibility = View.GONE
            authPanel.visibility = View.GONE
            emptyState.visibility = View.GONE

            if (authRepo.hasSavedRefreshToken()) {
                headerStatus.text = "  •  Signing in silently..."
                try {
                    val auth = authRepo.refreshAndLogin()
                    onAuthenticated(auth)
                    return@launch
                } catch (e: Exception) {
                    headerStatus.text = "  •  Session expired"
                    if (!interactive) {
                        showSignedOutDashboard()
                        return@launch
                    }
                }
            }
            if (!interactive) {
                showSignedOutDashboard()
                return@launch
            }

            try {
                headerStatus.text = "  •  Requesting Microsoft sign-in code..."
                authPanel.visibility = View.VISIBLE
                authCodeText.text = "…"
                authStatusText.text = "Contacting Microsoft…"
                authRetryBtn.visibility = View.GONE

                val dc = authRepo.startDeviceCodeAuth()
                pendingDeviceCode = dc
                authHintText.text =
                    "Sign in with your Microsoft account:\n1. Tap Open login page\n2. Enter the code on that page\n3. Come back to this app"
                authCodeText.text = dc.userCode
                authStatusText.text = "Waiting for approval… the app signs in by itself."
                headerStatus.text = "  •  Waiting for approval…"

                val auth = authRepo.pollDeviceCodeAndLogin(dc)
                authStatusText.text = "Approved — syncing your library…"
                headerStatus.text = "  •  Signed in, syncing library…"
                onAuthenticated(auth)
            } catch (e: Exception) {
                headerStatus.text = "  •  Sign-in failed"
                authPanel.visibility = View.VISIBLE
                authHintText.text = "Sign-in could not complete."
                authCodeText.text = "—"
                authStatusText.text = e.message ?: "Unknown error"
                authRetryBtn.visibility = View.VISIBLE
                pendingDeviceCode = null
            }
        }
    }

    private fun showSignedOutDashboard() {
        authPanel.visibility = View.GONE
        recyclerView.visibility = View.GONE
        searchBarRow.visibility = View.GONE
        footerHint.visibility = View.GONE
        emptyState.visibility = View.VISIBLE
        signOutBtn.text = "Sign in"
        headerStatus.text = "  •  Not signed in"
    }

    private suspend fun onAuthenticated(auth: XCloudSessionAuth) {
        sessionAuth = auth
        authPanel.visibility = View.GONE
        emptyState.visibility = View.GONE
        signOutBtn.text = "Sign out"
        updateRegionLabel()
        headerStatus.text = "  •  Loading Cloud Gaming library..."

        try {
            val titles = api.fetchTitles(auth.host, auth.gsToken) { partial ->
                runOnUiThread {
                    allTitles = partial
                    searchBarRow.visibility = View.VISIBLE
                    recyclerView.visibility = View.VISIBLE
                    footerHint.visibility = View.VISIBLE
                    applyLibraryFilter(keepFocus = true)
                    headerStatus.text = "  •  ${partial.size} recent titles (loading full catalog...)"
                }
            }
            allTitles = titles
            searchBarRow.visibility = View.VISIBLE
            recyclerView.visibility = View.VISIBLE
            footerHint.visibility = View.VISIBLE
            applyLibraryFilter(keepFocus = false)
        } catch (e: Exception) {
            headerStatus.text = "  •  Failed loading titles"
            authPanel.visibility = View.VISIBLE
            authHintText.text = "Signed in, but the library did not load."
            authCodeText.text = "—"
            authStatusText.text = e.message ?: "Unknown error"
            authRetryBtn.visibility = View.VISIBLE
        }
    }

    private fun applyLibraryFilter(keepFocus: Boolean) {
        val filtered = TitleLibraryFilter.filterAndSort(
            titles = allTitles,
            favoriteProductIds = favoriteIds,
            mode = filterMode,
            query = searchQuery,
        )
        titleAdapter.submit(filtered, favoriteIds)
        val regionTag = sessionAuth?.host?.substringBefore('.').orEmpty()
        headerStatus.text = "  •  ${filtered.size}/${allTitles.size} titles • ♥ ${favoriteIds.size} ($regionTag)"
        if (keepFocus || (recyclerView.focusedChild == null && !searchInput.hasFocus())) {
            recyclerView.post {
                recyclerView.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
        }
    }

    private fun toggleFavorite(title: CloudTitle) {
        favoriteIds = favoritesStore.toggle(title.productId)
        applyLibraryFilter(keepFocus = false)
    }

    private fun cycleRegion() {
        val auth = sessionAuth ?: return
        if (auth.regions.isEmpty()) return
        val curIdx = auth.regions.indexOfFirst { it.baseUri == auth.host }
        val next = auth.regions[(curIdx + 1) % auth.regions.size]
        authRepo.setPreferredRegionHost(next.baseUri)
        sessionAuth = auth.copy(host = next.baseUri)
        updateRegionLabel()
    }

    private fun updateRegionLabel() {
        val auth = sessionAuth ?: return
        val name = auth.regions.firstOrNull { it.baseUri == auth.host }?.name ?: auth.host.substringBefore('.')
        regionToggleBtn.text = "Region: $name"
    }

    private fun launchGame(title: CloudTitle) {
        val auth = sessionAuth ?: return
        val intent = Intent(this, StreamActivity::class.java).apply {
            putExtra(StreamActivity.EXTRA_HOST, auth.host)
            putExtra(StreamActivity.EXTRA_GS_TOKEN, auth.gsToken)
            putExtra(StreamActivity.EXTRA_TITLE_ID, title.titleId)
            putExtra(StreamActivity.EXTRA_TITLE_NAME, title.name)
            putExtra(StreamActivity.EXTRA_WIDTH, if (use1080p) 1920 else 1280)
            putExtra(StreamActivity.EXTRA_HEIGHT, if (use1080p) 1080 else 720)
            putExtra(StreamActivity.EXTRA_BITRATE_KBPS, if (use1080p) 12000 else 8000)
        }
        startActivity(intent)
    }

    private fun makeTopButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.parseColor("#F1F5F9"))
            background = makeCardBg(focused = false, accent = "#1E293B")
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(8) }
            setOnFocusChangeListener { v, hasFocus ->
                v.background = makeCardBg(focused = hasFocus, accent = "#1E293B")
                v.scaleX = if (hasFocus) 1.04f else 1.0f
                v.scaleY = if (hasFocus) 1.04f else 1.0f
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeCardBg(focused: Boolean, accent: String = "#181C26"): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.parseColor(if (focused) "#14532D" else accent))
            setStroke(dp(if (focused) 3 else 1), Color.parseColor(if (focused) "#34D399" else "#334155"))
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private inner class TitleAdapter(
        private val onSelect: (CloudTitle) -> Unit,
        private val onToggleFavorite: (CloudTitle) -> Unit,
    ) : RecyclerView.Adapter<TitleAdapter.VH>() {

        private var items: List<CloudTitle> = emptyList()
        private var favs: Set<String> = emptySet()

        fun submit(list: List<CloudTitle>, favorites: Set<String>) {
            items = list
            favs = favorites
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = FrameLayout(parent.context).apply {
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                clipToOutline = true
                background = makeCardBg(focused = false)
                setPadding(dp(3), dp(3), dp(3), dp(3))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(144),
                ).apply {
                    setMargins(dp(7), dp(7), dp(7), dp(7))
                }
            }

            val img = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#181C26"))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            card.addView(img)

            val label = TextView(parent.context).apply {
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#F8FAFC"))
                setBackgroundColor(Color.parseColor("#BB0B0F19"))
                setPadding(dp(10), dp(6), dp(10), dp(6))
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
                v.background = makeCardBg(focused = hasFocus)
                v.scaleX = if (hasFocus) 1.05f else 1.0f
                v.scaleY = if (hasFocus) 1.05f else 1.0f
                v.elevation = if (hasFocus) dp(8).toFloat() else 0f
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
