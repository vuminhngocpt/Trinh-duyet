package com.example.litebrowser

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.ImageViewCompat
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.UnsupportedEncodingException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private enum class DownloadState {
        RUNNING, PAUSED, COMPLETED, CANCELLED, FAILED
    }

    private data class BrowserTab(
        val id: Long,
        var url: String = HOME_URL,
        var title: String = "Trang chủ",
        var isDesktopMode: Boolean = false,
        var lastUsedAt: Long = SystemClock.elapsedRealtime(),
        var hasLoadedOnce: Boolean = false
    )

    private data class HomeSite(
        val id: String,
        var name: String,
        var url: String
    )

    private data class DownloadItem(
        val id: Long,
        val url: String,
        val fileName: String,
        val mimeType: String,
        var file: File? = null,
        var contentUri: Uri? = null,
        @Volatile var downloadedBytes: Long = 0L,
        @Volatile var totalBytes: Long = -1L,
        @Volatile var speedKBs: Double = 0.0,
        @Volatile var state: DownloadState = DownloadState.RUNNING,
        val pauseFlag: AtomicBoolean = AtomicBoolean(false),
        val cancelFlag: AtomicBoolean = AtomicBoolean(false)
    )

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var downloadStatusBar: LinearLayout
    private lateinit var tvDownloadTitle: TextView
    private lateinit var tvDownloadMeta: TextView
    private lateinit var pbDownload: ProgressBar
    private lateinit var geckoView: org.mozilla.geckoview.GeckoView
    private lateinit var ivTabSnapshot: ImageView
    private lateinit var btnExitFullscreen: ImageButton
    private lateinit var etUrl: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var btnTabs: ImageButton
    private lateinit var prefs: SharedPreferences

    private lateinit var themedIcons: List<ImageButton>
    private var session: GeckoSession? = null
    private var pendingSurfaceRecovery = false
    private var lastResumeRecoveryAt = 0L
    private var tabsDialog: AlertDialog? = null
    private var exitDialog: AlertDialog? = null
    private var homeSitesDialog: AlertDialog? = null
    private var activePopup: PopupWindow? = null

    private val tabs = mutableListOf<BrowserTab>()
    private val homeSites = mutableListOf<HomeSite>()
    private val sessionCache = LinkedHashMap<Long, GeckoSession>()
    private var activeSnapshotTabId: Long? = null
    private var activeSnapshotBitmap: Bitmap? = null

    private val faviconCache = ConcurrentHashMap<String, Bitmap>()
    private val faviconLoading = ConcurrentHashMap<String, Boolean>()

    private var activeTabIndex = 0
    private var nextTabId = 1L

    private val downloadExecutor = Executors.newCachedThreadPool()
    private val downloads = LinkedHashMap<Long, DownloadItem>()
    private val activeWorkers = ConcurrentHashMap<Long, Boolean>()
    private var pendingDownloadItem: DownloadItem? = null
    private var nextDownloadId = 1L

    private val uiHandler = Handler(Looper.getMainLooper())
    private var isPollingDownloads = false

    private val hideSnapshotRunnable = Runnable {
        if (::ivTabSnapshot.isInitialized) {
            ivTabSnapshot.animate().cancel()
            ivTabSnapshot.visibility = View.GONE
            ivTabSnapshot.alpha = 1f
        }
    }

    private val preloadBackgroundRunnable = Runnable {
        preloadBackgroundTabs()
    }

    private val downloadPollRunnable = object : Runnable {
        override fun run() {
            updateDownloadBarUi()
            if (hasActiveDownloads()) {
                uiHandler.postDelayed(this, 600L)
            } else {
                isPollingDownloads = false
            }
        }
    }

    private val surfaceRecoveryRunnable = Runnable {
        val current = session ?: return@Runnable
        val tab = currentTabOrNull() ?: return@Runnable
        val savedUrl = prefs.getString(KEY_LAST_URL, tab.url).orEmpty()
        if (isSupportedUrl(savedUrl) &&
            (etUrl.text.toString() == "about:blank" || tab.url == "about:blank")
        ) {
            tab.url = savedUrl
            etUrl.setText(toDisplayUrl(savedUrl))
            try {
                current.loadUri(savedUrl)
            } catch (_: Exception) {
            }
        }
        scheduleHideSnapshot(350L)
    }

    private var canGoBack = false
    private var canGoForward = false
    private var isFullscreen = false

    private var isBarsAutoHidden = false
    private var lastTouchY = 0f
    private var lastBarToggleTime = 0L

    companion object {
        const val HOME_URL = "resource://android/assets/home.html"
        private const val HOME_DISPLAY_URL = "lite://home"
        private const val PREFS_NAME = "LiteBrowserPrefs"
        private const val KEY_BOOKMARKS = "bookmarks"
        private const val KEY_LAST_URL = "last_url"
        private const val KEY_HOME_SITES = "home_sites_vn"
        private const val KEY_SEARCH_ENGINE = "search_engine"
        private const val REQUEST_STORAGE_PERMISSION = 1001
        private const val EXIT_RED_COLOR = "#FF5252"

        private val SEARCH_ENGINES = listOf(
            Triple("google", "Google", "https://www.google.com/search?q="),
            Triple("coccoc", "Cốc Cốc", "https://coccoc.com/search?query="),
            Triple("bing", "Bing", "https://www.bing.com/search?q="),
            Triple("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=")
        )

        private val DEFAULT_VN_SITES = listOf(
            HomeSite("vnexpress", "VnExpress", "https://vnexpress.net"),
            HomeSite("tuoitre", "Tuổi Trẻ", "https://tuoitre.vn"),
            HomeSite("dantri", "Dân Trí", "https://dantri.com.vn"),
            HomeSite("thanhnien", "Thanh Niên", "https://thanhnien.vn"),
            HomeSite("youtube", "YouTube", "https://m.youtube.com"),
            HomeSite("facebook", "Facebook", "https://m.facebook.com"),
            HomeSite("tiktok", "TikTok", "https://www.tiktok.com"),
            HomeSite("shopee", "Shopee", "https://shopee.vn"),
            HomeSite("lazada", "Lazada", "https://www.lazada.vn"),
            HomeSite("baomoi", "Báo Mới", "https://baomoi.com"),
            HomeSite("cafef", "CafeF", "https://cafef.vn"),
            HomeSite("github", "GitHub", "https://github.com")
        )

        @Volatile
        private var runtimeInstance: GeckoRuntime? = null

        private fun getRuntime(context: Context): GeckoRuntime {
            val existing = runtimeInstance
            if (existing != null) return existing
            return synchronized(this) {
                runtimeInstance ?: GeckoRuntime.create(
                    context.applicationContext,
                    GeckoRuntimeSettings.Builder()
                        .remoteDebuggingEnabled(false)
                        .build()
                ).also { runtimeInstance = it }
            }
        }
    }

    private fun isHomeUrl(url: String?): Boolean =
        url == HOME_URL ||
            url == HOME_DISPLAY_URL ||
            url?.startsWith("resource://android/assets/home.html") == true

    private fun isSupportedUrl(url: String?): Boolean =
        !url.isNullOrBlank() &&
            (url.startsWith("http://") || url.startsWith("https://") || isHomeUrl(url))

    private fun toDisplayUrl(url: String): String =
        if (isHomeUrl(url)) HOME_DISPLAY_URL else url

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
        } catch (_: Exception) {
        }

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        loadHomeSites()
        getRuntime(this)

        rootLayout = findViewById(R.id.rootLayout)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        downloadStatusBar = findViewById(R.id.downloadStatusBar)
        tvDownloadTitle = findViewById(R.id.tvDownloadTitle)
        tvDownloadMeta = findViewById(R.id.tvDownloadMeta)
        pbDownload = findViewById(R.id.pbDownload)
        geckoView = findViewById(R.id.geckoView)
        btnExitFullscreen = findViewById(R.id.btnExitFullscreen)
        etUrl = findViewById(R.id.etUrl)
        progressBar = findViewById(R.id.progressBar)

        ivTabSnapshot = createSnapshotOverlayIfNeeded()

        btnTabs = findViewById(R.id.btnTabs)
        val btnReload = findViewById<ImageButton>(R.id.btnReload)
        val btnBack = findViewById<ImageButton>(R.id.btnBack)
        val btnForward = findViewById<ImageButton>(R.id.btnForward)
        val btnMenu = findViewById<ImageButton>(R.id.btnMenu)

        themedIcons = listOf(btnTabs, btnReload, btnBack, btnForward, btnMenu)

        setupWindowInsets()

        etUrl.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            ) {
                loadUrlOrSearch(etUrl.text.toString().trim())
                hideKeyboard()
                true
            } else {
                false
            }
        }

        btnTabs.setOnClickListener { showTabsDialog() }
        btnReload.setOnClickListener {
            val tab = currentTabOrNull() ?: return@setOnClickListener
            showSnapshotOverlay(tab.id)
            try {
                session?.stop()
                session?.loadUri(tab.url)
            } catch (_: Exception) {
                recoverAfterMultitask(fromStop = true)
            }
        }
        btnBack.setOnClickListener { if (canGoBack) session?.goBack() }
        btnForward.setOnClickListener { if (canGoForward) session?.goForward() }
        btnMenu.setOnClickListener { showPopupMenu(it) }
        downloadStatusBar.setOnClickListener { showDownloadsTabDialog() }
        btnExitFullscreen.setOnClickListener { setFullscreen(false) }

        applyDefaultChromeStyle()

        val restored = loadSavedTabsFromDisk()
        if (!restored) {
            val savedStateUrl = savedInstanceState?.getString(KEY_LAST_URL)
            val initialUrl = listOfNotNull(savedStateUrl, prefs.getString(KEY_LAST_URL, null), HOME_URL)
                .firstOrNull { isSupportedUrl(it) }
                ?: HOME_URL
            tabs.add(BrowserTab(id = nextTabId++, url = initialUrl, title = "Trang chủ"))
        }
        switchToTab(activeTabIndex.coerceIn(0, tabs.lastIndex))
    }

    private fun currentSearchEnginePrefix(): String {
        val key = prefs.getString(KEY_SEARCH_ENGINE, "google")
        return SEARCH_ENGINES.firstOrNull { it.first == key }?.third
            ?: "https://www.google.com/search?q="
    }

    private fun showSearchEngineDialog() {
        val currentKey = prefs.getString(KEY_SEARCH_ENGINE, "google")
        val labels = SEARCH_ENGINES.map { (key, name, _) ->
            if (key == currentKey) "$name (Đang chọn)" else name
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Chọn công cụ tìm kiếm")
            .setItems(labels) { _, which ->
                val selected = SEARCH_ENGINES[which]
                prefs.edit().putString(KEY_SEARCH_ENGINE, selected.first).apply()
                Toast.makeText(this, "Đã chọn ${selected.second}.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun loadHomeSites() {
        homeSites.clear()
        val raw = prefs.getString(KEY_HOME_SITES, null)
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").trim()
                    val url = obj.optString("url").trim()
                    if (name.isNotEmpty() && (url.startsWith("http://") || url.startsWith("https://"))) {
                        homeSites.add(
                            HomeSite(
                                id = obj.optString("id", "site_$i"),
                                name = name,
                                url = url
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }
        if (homeSites.isEmpty()) {
            homeSites.addAll(DEFAULT_VN_SITES.map { it.copy() })
            saveHomeSites()
        }
    }

    private fun saveHomeSites() {
        val arr = JSONArray()
        homeSites.forEach { site ->
            arr.put(
                JSONObject().apply {
                    put("id", site.id)
                    put("name", site.name)
                    put("url", site.url)
                }
            )
        }
        prefs.edit().putString(KEY_HOME_SITES, arr.toString()).apply()
    }

    private fun normalizeSiteUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> null
        }
    }

    private fun showHomeSitesMenuDialog() {
        homeSitesDialog?.dismiss()

        val dp = resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()

        val panelBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = px(22f).toFloat()
            setColor(Color.argb(248, 255, 255, 255))
            setStroke(px(1.2f).coerceAtLeast(1), Color.argb(210, 224, 229, 236))
        }

        val rootCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            setPadding(px(14f), px(14f), px(14f), px(12f))
        }

        val tvHeader = TextView(this).apply {
            text = "Menu trang web VN (${homeSites.size})"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1A1C1E"))
            setPadding(px(4f), 0, px(4f), px(10f))
        }
        rootCard.addView(tvHeader)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(listContainer)
        rootCard.addView(scroll)

        val dialog = AlertDialog.Builder(this)
            .setView(rootCard)
            .create()

        fun rebuildList() {
            listContainer.removeAllViews()
            tvHeader.text = "Menu trang web VN (${homeSites.size})"

            homeSites.forEachIndexed { idx, site ->
                val rowBg = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = px(15f).toFloat()
                    setColor(Color.WHITE)
                    setStroke(px(1f).coerceAtLeast(1), Color.parseColor("#E3E8EF"))
                }

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = rowBg
                    setPadding(px(10f), px(8f), px(8f), px(8f))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx < homeSites.lastIndex) bottomMargin = px(8f)
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        loadUrlOrSearch(site.url)
                    }
                    setOnLongClickClickOrEdit(idx) { rebuildList() }
                }

                val ivLogo = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = LinearLayout.LayoutParams(px(28f), px(28f)).apply {
                        rightMargin = px(10f)
                    }
                }
                loadFavicon(site.url, ivLogo)

                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val tvName = TextView(this).apply {
                    text = site.name
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor("#1A1C1E"))
                    maxLines = 1
                }
                val tvUrl = TextView(this).apply {
                    text = site.url
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#5F6368"))
                    maxLines = 1
                }
                textCol.addView(tvName)
                textCol.addView(tvUrl)

                val btnEdit = TextView(this).apply {
                    text = "Sửa"
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor("#1A73E8"))
                    setPadding(px(8f), px(5f), px(8f), px(5f))
                    setOnClickListener {
                        showAddOrEditSiteDialog(editIndex = idx) {
                            rebuildList()
                        }
                    }
                }

                val btnDelete = TextView(this).apply {
                    text = "Xóa"
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor(EXIT_RED_COLOR))
                    setPadding(px(8f), px(5f), px(4f), px(5f))
                    setOnClickListener {
                        homeSites.removeAt(idx)
                        saveHomeSites()
                        rebuildList()
                    }
                }

                row.addView(ivLogo)
                row.addView(textCol)
                row.addView(btnEdit)
                row.addView(btnDelete)
                listContainer.addView(row)
            }
        }

        rebuildList()

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, px(12f), 0, 0)
        }

        fun makeBtn(label: String, isPrimary: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (isPrimary) Color.WHITE else Color.parseColor("#1A73E8"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = px(12f).toFloat()
                if (isPrimary) {
                    setColor(Color.parseColor("#1A73E8"))
                } else {
                    setColor(Color.parseColor("#F1F5FB"))
                    setStroke(px(1f).coerceAtLeast(1), Color.parseColor("#D5E1F5"))
                }
            }
            setPadding(px(12f), px(8f), px(12f), px(8f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = px(8f) }
            setOnClickListener { onClick() }
        }

        footer.addView(makeBtn("Mặc định VN", false) {
            homeSites.clear()
            homeSites.addAll(DEFAULT_VN_SITES.map { it.copy() })
            saveHomeSites()
            rebuildList()
            Toast.makeText(this, "Đã khôi phục danh sách VN mặc định.", Toast.LENGTH_SHORT).show()
        })
        footer.addView(makeBtn("+ Thêm", true) {
            showAddOrEditSiteDialog(editIndex = -1) {
                rebuildList()
            }
        })
        rootCard.addView(footer)

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    dialog.window?.decorView?.setRenderEffect(
                        RenderEffect.createBlurEffect(6f, 6f, Shader.TileMode.CLAMP)
                    )
                } catch (_: Exception) {
                }
            }
        }
        dialog.setOnDismissListener {
            if (homeSitesDialog === dialog) homeSitesDialog = null
        }
        homeSitesDialog = dialog
        dialog.show()
    }

    private fun View.setOnLongClickClickOrEdit(index: Int, onChanged: () -> Unit) {
        setOnLongClickListener {
            val site = homeSites.getOrNull(index) ?: return@setOnLongClickListener true
            val options = arrayOf("Sửa trang này", "Xóa trang này", "Thêm trang mới")
            AlertDialog.Builder(this@MainActivity)
                .setTitle(site.name)
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> showAddOrEditSiteDialog(editIndex = index, onSaved = onChanged)
                        1 -> {
                            homeSites.removeAt(index)
                            saveHomeSites()
                            onChanged()
                        }
                        2 -> showAddOrEditSiteDialog(editIndex = -1, onSaved = onChanged)
                    }
                }
                .show()
            true
        }
    }

    private fun showAddOrEditSiteDialog(editIndex: Int, onSaved: () -> Unit) {
        val existing = homeSites.getOrNull(editIndex)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(14), px(20), px(4))
        }

        val etName = EditText(this).apply {
            hint = "Tên trang web (VD: Báo Mới)"
            setText(existing?.name.orEmpty())
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val etSiteUrl = EditText(this).apply {
            hint = "URL (VD: https://baomoi.com)"
            setText(existing?.url ?: "https://")
            maxLines = 1
            inputType = InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT
        }
        form.addView(etName)
        form.addView(etSiteUrl)

        AlertDialog.Builder(this)
            .setTitle(if (existing != null) "Sửa trang web" else "Thêm trang web")
            .setView(form)
            .setPositiveButton("Lưu") { _, _ ->
                val name = etName.text.toString().trim()
                val url = normalizeSiteUrl(etSiteUrl.text.toString())
                if (name.isEmpty() || url == null) {
                    Toast.makeText(this, "Vui lòng nhập tên và URL hợp lệ.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (existing != null) {
                    homeSites[editIndex] = existing.copy(name = name, url = url)
                } else {
                    homeSites.add(HomeSite(id = "custom_${System.currentTimeMillis()}", name = name, url = url))
                }
                saveHomeSites()
                onSaved()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun tabStateFile(): File {
        val dir = File(filesDir, "browser_state").apply { if (!exists()) mkdirs() }
        return File(dir, "tabs_state.json")
    }

    private fun saveTabsToDisk() {
        try {
            val arr = JSONArray()
            tabs.forEach { tab ->
                arr.put(
                    JSONObject().apply {
                        put("id", tab.id)
                        put("url", tab.url)
                        put("title", tab.title)
                        put("desktop", tab.isDesktopMode)
                        put("loaded", tab.hasLoadedOnce)
                    }
                )
            }
            val payload = JSONObject().apply {
                put("activeIndex", activeTabIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0)))
                put("nextTabId", nextTabId)
                put("tabs", arr)
            }.toString()

            val file = tabStateFile()
            FileOutputStream(file).use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        } catch (_: Exception) {
        }
    }

    private fun loadSavedTabsFromDisk(): Boolean {
        val file = tabStateFile()
        if (!file.exists()) return false
        return try {
            val text = file.readText(Charsets.UTF_8)
            val root = JSONObject(text)
            val arr = root.optJSONArray("tabs") ?: return false
            if (arr.length() == 0) return false

            tabs.clear()
            var maxId = 0L
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optLong("id", (i + 1).toLong())
                val rawUrl = obj.optString("url", HOME_URL)
                val url = rawUrl.takeIf { isSupportedUrl(it) } ?: HOME_URL
                val title = obj.optString("title", "Tab mới")
                val desktop = obj.optBoolean("desktop", false)
                val loaded = obj.optBoolean("loaded", false)
                if (id > maxId) maxId = id
                tabs.add(
                    BrowserTab(
                        id = id,
                        url = url,
                        title = title,
                        isDesktopMode = desktop,
                        hasLoadedOnce = loaded
                    )
                )
            }
            if (tabs.isEmpty()) return false
            nextTabId = maxOf(root.optLong("nextTabId", maxId + 1L), maxId + 1L)
            activeTabIndex = root.optInt("activeIndex", 0).coerceIn(0, tabs.lastIndex)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun clearActiveSnapshotCache(tabId: Long? = null) {
        if (tabId == null || activeSnapshotTabId == tabId) {
            if (::ivTabSnapshot.isInitialized) {
                val currentBmp = (ivTabSnapshot.drawable as? BitmapDrawable)?.bitmap
                if (currentBmp != null && currentBmp === activeSnapshotBitmap) {
                    ivTabSnapshot.setImageDrawable(null)
                }
            }
            activeSnapshotBitmap?.let { if (!it.isRecycled) it.recycle() }
            activeSnapshotBitmap = null
            activeSnapshotTabId = null
        }
    }

    private fun deleteTabStorage(tabId: Long) {
        clearActiveSnapshotCache(tabId)
        val snap = snapshotFile(tabId)
        if (snap.exists()) snap.delete()
        saveTabsToDisk()
    }

    private fun createSnapshotOverlayIfNeeded(): ImageView {
        val parent = geckoView.parent as? ViewGroup ?: return ImageView(this)
        val existing = parent.findViewWithTag<ImageView>("tab_snapshot_overlay")
        if (existing != null) return existing

        val overlay = ImageView(this).apply {
            tag = "tab_snapshot_overlay"
            scaleType = ImageView.ScaleType.FIT_XY
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val index = (parent.indexOfChild(geckoView) + 1).coerceAtMost(parent.childCount)
        val lp = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        parent.addView(overlay, index, lp)
        return overlay
    }

    private fun maxBackgroundSessionsForDevice(): Int {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        val memClass = am?.memoryClass ?: 128

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            val info = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            val totalGb = info.totalMem / (1024.0 * 1024.0 * 1024.0)
            return when {
                isLowRam || info.lowMemory || totalGb < 2.5 || memClass <= 96 -> 1
                totalGb < 5.5 -> 2
                else -> 3
            }
        }
        return if (isLowRam || memClass <= 96) 1 else 2
    }

    private fun snapshotFile(tabId: Long): File {
        val dir = File(filesDir, "tab_snapshots").apply { if (!exists()) mkdirs() }
        return File(dir, "tab_$tabId.jpg")
    }

    private fun faviconFile(host: String): File {
        val dir = File(filesDir, "favicons").apply { if (!exists()) mkdirs() }
        val safeName = host.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(dir, "$safeName.png")
    }

    private fun loadFavicon(url: String, target: ImageView) {
        if (isHomeUrl(url)) {
            target.setImageResource(android.R.drawable.ic_menu_compass)
            return
        }
        val host = runCatching { Uri.parse(url).host?.lowercase(Locale.US) }.getOrNull()
        if (host.isNullOrBlank()) {
            target.setImageResource(android.R.drawable.ic_menu_compass)
            return
        }

        faviconCache[host]?.let { cached ->
            if (!cached.isRecycled) {
                target.setImageBitmap(cached)
                return
            }
        }

        target.setImageResource(android.R.drawable.ic_menu_compass)
        if (faviconLoading.putIfAbsent(host, true) != null) return

        downloadExecutor.execute {
            var bmp: Bitmap? = null
            try {
                val diskFile = faviconFile(host)
                if (diskFile.exists()) {
                    bmp = BitmapFactory.decodeFile(diskFile.absolutePath)
                }
                if (bmp == null) {
                    val iconUrl = "https://www.google.com/s2/favicons?sz=64&domain=${URLEncoder.encode(host, "UTF-8")}"
                    val conn = (URL(iconUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 6000
                        readTimeout = 8000
                        instanceFollowRedirects = true
                    }
                    conn.inputStream.use { input ->
                        bmp = BitmapFactory.decodeStream(input)
                    }
                    conn.disconnect()
                    bmp?.let { decoded ->
                        FileOutputStream(diskFile).use { out ->
                            decoded.compress(Bitmap.CompressFormat.PNG, 90, out)
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                faviconLoading.remove(host)
                val finalBmp = bmp
                uiHandler.post {
                    if (finalBmp != null && !finalBmp.isRecycled) {
                        faviconCache[host] = finalBmp
                        target.setImageBitmap(finalBmp)
                    }
                }
            }
        }
    }

    private fun captureCurrentTabSnapshot(tab: BrowserTab?) {
        if (tab == null || !::geckoView.isInitialized || geckoView.width <= 0 || geckoView.height <= 0) return

        val surfaceView = findSurfaceView(geckoView)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            surfaceView != null && surfaceView.holder.surface.isValid &&
            surfaceView.width > 0 && surfaceView.height > 0
        ) {
            val w = (surfaceView.width / 2).coerceAtLeast(1)
            val h = (surfaceView.height / 2).coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            try {
                PixelCopy.request(surfaceView, bmp, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        saveSnapshot(tab.id, bmp)
                    } else if (!bmp.isRecycled) {
                        bmp.recycle()
                    }
                }, uiHandler)
                return
            } catch (_: Exception) {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }

        try {
            val w = (geckoView.width / 2).coerceAtLeast(1)
            val h = (geckoView.height / 2).coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            canvas.scale(0.5f, 0.5f)
            geckoView.draw(canvas)
            saveSnapshot(tab.id, bmp)
        } catch (_: Exception) {
        }
    }

    private fun saveSnapshot(tabId: Long, bitmap: Bitmap) {
        val outFile = snapshotFile(tabId)
        downloadExecutor.execute {
            try {
                FileOutputStream(outFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 70, out)
                }
            } catch (_: Exception) {
            } finally {
                uiHandler.post {
                    if (activeSnapshotTabId == tabId && activeSnapshotBitmap !== bitmap) {
                        activeSnapshotBitmap?.let { if (!it.isRecycled) it.recycle() }
                        activeSnapshotBitmap = bitmap
                    } else if (activeSnapshotBitmap !== bitmap && !bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }
            }
        }
    }

    private fun loadSnapshot(tabId: Long): Bitmap? {
        if (activeSnapshotTabId == tabId) {
            activeSnapshotBitmap?.let { if (!it.isRecycled) return it }
        }
        val file = snapshotFile(tabId)
        if (!file.exists()) return null
        return try {
            BitmapFactory.decodeFile(file.absolutePath)?.also { decoded ->
                clearActiveSnapshotCache()
                activeSnapshotTabId = tabId
                activeSnapshotBitmap = decoded
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun showSnapshotOverlay(tabId: Long) {
        uiHandler.removeCallbacks(hideSnapshotRunnable)
        val bmp = loadSnapshot(tabId) ?: return
        ivTabSnapshot.animate().cancel()
        ivTabSnapshot.alpha = 1f
        ivTabSnapshot.setImageBitmap(bmp)
        ivTabSnapshot.setBackgroundColor(Color.WHITE)
        ivTabSnapshot.visibility = View.VISIBLE
    }

    private fun scheduleHideSnapshot(delayMs: Long = 350L) {
        uiHandler.removeCallbacks(hideSnapshotRunnable)
        uiHandler.postDelayed(hideSnapshotRunnable, delayMs)
    }

    private fun findSurfaceView(view: View): SurfaceView? {
        if (view is SurfaceView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findSurfaceView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        uiHandler.removeCallbacks(preloadBackgroundRunnable)
        saveTabsToDisk()
        trimBackgroundSessions(keepCount = 1)
        clearActiveSnapshotCache()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                uiHandler.removeCallbacks(preloadBackgroundRunnable)
                saveTabsToDisk()
                trimBackgroundSessions(keepCount = 1)
                clearActiveSnapshotCache()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                uiHandler.removeCallbacks(preloadBackgroundRunnable)
                saveTabsToDisk()
                trimBackgroundSessions(keepCount = 1)
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!isFullscreen && ::geckoView.isInitialized) {
            val loc = IntArray(2)
            geckoView.getLocationOnScreen(loc)
            val inGecko = ev.rawY >= loc[1] && ev.rawY <= loc[1] + geckoView.height
            if (inGecko) {
                val slop = ViewConfiguration.get(this).scaledTouchSlop * 1.4f
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> lastTouchY = ev.rawY
                    MotionEvent.ACTION_MOVE -> {
                        val dy = ev.rawY - lastTouchY
                        if (dy < -slop) {
                            setChromeBarsVisible(false)
                            lastTouchY = ev.rawY
                        } else if (dy > slop) {
                            setChromeBarsVisible(true)
                            lastTouchY = ev.rawY
                        }
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val url = tabs.getOrNull(activeTabIndex)?.url
        if (isSupportedUrl(url) && !isHomeUrl(url)) {
            outState.putString(KEY_LAST_URL, url)
            prefs.edit().putString(KEY_LAST_URL, url).apply()
        }
        saveTabsToDisk()
    }

    override fun onPause() {
        super.onPause()
        activePopup?.dismiss()
        activePopup = null
        uiHandler.removeCallbacks(surfaceRecoveryRunnable)
        uiHandler.removeCallbacks(preloadBackgroundRunnable)
        val tab = tabs.getOrNull(activeTabIndex)
        captureCurrentTabSnapshot(tab)
        saveTabsToDisk()
        session?.setActive(false)
        val url = tab?.url
        if (isSupportedUrl(url) && !isHomeUrl(url)) {
            prefs.edit().putString(KEY_LAST_URL, url).apply()
        }
    }

    override fun onStop() {
        super.onStop()
        pendingSurfaceRecovery = true
        saveTabsToDisk()
    }

    override fun onResume() {
        super.onResume()
        val tab = currentTabOrNull() ?: run {
            if (!loadSavedTabsFromDisk()) {
                tabs.add(BrowserTab(id = nextTabId++, url = HOME_URL, title = "Trang chủ"))
            }
            switchToTab(activeTabIndex.coerceIn(0, tabs.lastIndex))
            return
        }

        showSnapshotOverlay(tab.id)

        val savedUrl = prefs.getString(KEY_LAST_URL, tab.url)
            ?.takeIf { isSupportedUrl(it) }
            ?: tab.url
        if (isSupportedUrl(savedUrl) && etUrl.text.toString() == "about:blank") {
            etUrl.setText(toDisplayUrl(savedUrl))
        }

        val fromStop = pendingSurfaceRecovery
        pendingSurfaceRecovery = false
        recoverAfterMultitask(fromStop = fromStop)

        ViewCompat.requestApplyInsets(rootLayout)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean) {
        super.onMultiWindowModeChanged(isInMultiWindowMode)
        currentTabOrNull()?.let { showSnapshotOverlay(it.id) }
        uiHandler.postDelayed({ recoverAfterMultitask(fromStop = false) }, 180L)
    }

    private fun recoverAfterMultitask(fromStop: Boolean) {
        resetChromeBarsImmediate()
        themedIcons.forEach { it.isEnabled = true }

        val tab = currentTabOrNull() ?: return
        val runtime = getRuntime(this)

        if (fromStop) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastResumeRecoveryAt < 1000L) return
            lastResumeRecoveryAt = now

            val old = sessionCache.remove(tab.id) ?: session
            try {
                geckoView.releaseSession()
            } catch (_: Exception) {
            }
            try {
                old?.setActive(false)
                old?.close()
            } catch (_: Exception) {
            }

            val freshSession = createGeckoSession(tab.isDesktopMode)
            freshSession.open(runtime)
            sessionCache[tab.id] = freshSession
            session = freshSession
            freshSession.setActive(true)
            geckoView.setSession(freshSession)

            val targetUrl = if (isHomeUrl(tab.url)) {
                HOME_URL
            } else {
                prefs.getString(KEY_LAST_URL, tab.url)?.takeIf { isSupportedUrl(it) } ?: tab.url
            }
            tab.url = targetUrl
            tab.hasLoadedOnce = true
            etUrl.setText(toDisplayUrl(targetUrl))

            showSnapshotOverlay(tab.id)
            freshSession.loadUri(targetUrl)
            scheduleHideSnapshot(2500L)
            scheduleBackgroundPreload(1400L)
            return
        }

        val current = session ?: run {
            switchToTab(activeTabIndex)
            return
        }
        try {
            if (!current.isOpen) {
                current.open(runtime)
            }
            if (geckoView.session !== current) {
                geckoView.setSession(current)
            }
            current.setActive(true)
        } catch (_: Exception) {
            switchToTab(activeTabIndex)
            return
        }

        geckoView.post {
            geckoView.visibility = View.VISIBLE
            geckoView.requestLayout()
            geckoView.invalidate()
            findSurfaceView(geckoView)?.let { sv ->
                sv.visibility = View.VISIBLE
                sv.requestLayout()
                sv.invalidate()
            }
            scheduleHideSnapshot(500L)
        }
        scheduleBackgroundPreload(1200L)
    }

    private fun scheduleBackgroundPreload(delayMs: Long = 1000L) {
        uiHandler.removeCallbacks(preloadBackgroundRunnable)
        uiHandler.postDelayed(preloadBackgroundRunnable, delayMs)
    }

    private fun preloadBackgroundTabs() {
        if (isFinishing || isDestroyed) return
        val maxKeep = maxBackgroundSessionsForDevice()
        if (maxKeep <= 1) return

        val activeTab = currentTabOrNull() ?: return
        val runtime = getRuntime(this)
        val candidates = tabs
            .filter { it.id != activeTab.id && isSupportedUrl(it.url) }
            .sortedByDescending { it.lastUsedAt }

        for (bgTab in candidates) {
            if (sessionCache.size >= maxKeep) break
            val existing = sessionCache[bgTab.id]
            if (existing != null) {
                if (!existing.isOpen) {
                    try {
                        existing.open(runtime)
                    } catch (_: Exception) {
                        continue
                    }
                }
                existing.setActive(false)
                continue
            }

            try {
                val bgSession = createGeckoSession(bgTab.isDesktopMode)
                bgSession.open(runtime)
                bgSession.setActive(false)
                sessionCache[bgTab.id] = bgSession
                if (!bgTab.hasLoadedOnce) {
                    bgTab.hasLoadedOnce = true
                    bgSession.loadUri(bgTab.url)
                }
            } catch (_: Exception) {
            }
        }
        trimBackgroundSessions(keepCount = maxKeep)
    }

    private fun setChromeBarsVisible(visible: Boolean) {
        if (isFullscreen) return
        val shouldHide = !visible
        if (isBarsAutoHidden == shouldHide) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastBarToggleTime < 180L) return
        lastBarToggleTime = now
        isBarsAutoHidden = shouldHide

        val topTargetY = if (visible) 0f else -topBar.height.toFloat().coerceAtLeast(160f)
        val bottomTargetY = if (visible) 0f else bottomBar.height.toFloat().coerceAtLeast(150f)

        topBar.animate().cancel()
        bottomBar.animate().cancel()

        if (visible) {
            topBar.visibility = View.VISIBLE
            bottomBar.visibility = View.VISIBLE
        }

        topBar.animate()
            .translationY(topTargetY)
            .setDuration(160L)
            .withEndAction {
                if (!visible && isBarsAutoHidden && !isFullscreen) {
                    topBar.visibility = View.GONE
                }
            }
            .start()

        bottomBar.animate()
            .translationY(bottomTargetY)
            .setDuration(160L)
            .withEndAction {
                if (!visible && isBarsAutoHidden && !isFullscreen) {
                    bottomBar.visibility = View.GONE
                }
            }
            .start()

        if (visible) {
            updateDownloadBarUi()
        } else {
            downloadStatusBar.visibility = View.GONE
        }
    }

    private fun resetChromeBarsImmediate() {
        isBarsAutoHidden = false
        topBar.animate().cancel()
        bottomBar.animate().cancel()
        topBar.translationY = 0f
        bottomBar.translationY = 0f
        if (!isFullscreen) {
            topBar.visibility = View.VISIBLE
            bottomBar.visibility = View.VISIBLE
            updateDownloadBarUi()
        }
    }

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            if (isFullscreen) {
                view.setPadding(0, 0, 0, 0)
            } else {
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }

        val dp = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(btnExitFullscreen) { btn, insets ->
            val cutoutTop = insets.getInsets(WindowInsetsCompat.Type.displayCutout()).top
            val lp = btn.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.topMargin = cutoutTop + (12 * dp).toInt()
                btn.layoutParams = lp
            }
            insets
        }

        ViewCompat.requestApplyInsets(rootLayout)
    }

    private fun setFullscreen(enabled: Boolean) {
        isFullscreen = enabled

        topBar.animate().cancel()
        bottomBar.animate().cancel()
        topBar.translationY = 0f
        bottomBar.translationY = 0f
        isBarsAutoHidden = false

        topBar.visibility = if (enabled) View.GONE else View.VISIBLE
        bottomBar.visibility = if (enabled) View.GONE else View.VISIBLE
        btnExitFullscreen.visibility = if (enabled) View.VISIBLE else View.GONE

        if (enabled) {
            downloadStatusBar.visibility = View.GONE
            rootLayout.setPadding(0, 0, 0, 0)
        } else {
            updateDownloadBarUi()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (enabled) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
            }
        }

        try {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

            if (enabled) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        } catch (_: Exception) {
        }

        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (enabled) {
            (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN)
        } else {
            View.SYSTEM_UI_FLAG_VISIBLE
        }

        ViewCompat.requestApplyInsets(rootLayout)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        if (isFullscreen) {
            setFullscreen(true)
        } else {
            recoverAfterMultitask(fromStop = false)
        }
    }

    private fun currentTabOrNull(): BrowserTab? = tabs.getOrNull(activeTabIndex)

    private fun currentTab(): BrowserTab = tabs[activeTabIndex]

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return

        val prevTab = tabs.getOrNull(activeTabIndex)
        if (prevTab != null && session != null && prevTab.id != tabs[index].id) {
            captureCurrentTabSnapshot(prevTab)
            session?.setActive(false)
        }

        activeTabIndex = index
        val tab = currentTab()
        tab.lastUsedAt = SystemClock.elapsedRealtime()

        showSnapshotOverlay(tab.id)
        resetChromeBarsImmediate()
        etUrl.setText(toDisplayUrl(tab.url))
        canGoBack = false
        canGoForward = false

        val runtime = getRuntime(this)
        val existing = sessionCache[tab.id]
        val targetSession: GeckoSession
        val isFreshSession: Boolean

        if (existing != null) {
            targetSession = existing
            if (!targetSession.isOpen) {
                targetSession.open(runtime)
            }
            isFreshSession = false
        } else {
            targetSession = createGeckoSession(tab.isDesktopMode)
            targetSession.open(runtime)
            sessionCache[tab.id] = targetSession
            isFreshSession = true
        }

        sessionCache.remove(tab.id)
        sessionCache[tab.id] = targetSession

        session = targetSession
        targetSession.setActive(true)
        try {
            geckoView.releaseSession()
        } catch (_: Exception) {
        }
        geckoView.setSession(targetSession)

        if (isFreshSession || !tab.hasLoadedOnce) {
            tab.hasLoadedOnce = true
            targetSession.loadUri(tab.url)
            scheduleHideSnapshot(1200L)
        } else {
            geckoView.post {
                geckoView.invalidate()
                findSurfaceView(geckoView)?.invalidate()
                scheduleHideSnapshot(400L)
            }
        }

        saveTabsToDisk()
        trimBackgroundSessions(keepCount = maxBackgroundSessionsForDevice())
        scheduleBackgroundPreload(1200L)
        updateTabButtonBadge()
    }

    private fun trimBackgroundSessions(keepCount: Int) {
        val activeId = tabs.getOrNull(activeTabIndex)?.id
        val maxEntries = keepCount.coerceAtLeast(1)
        if (sessionCache.size <= maxEntries) return

        val lruOrder = tabs.sortedBy { it.lastUsedAt }.map { it.id }
        val candidates = lruOrder.filter { it != activeId && sessionCache.containsKey(it) }.toMutableList()

        for (key in sessionCache.keys) {
            if (key != activeId && !candidates.contains(key)) {
                candidates.add(0, key)
            }
        }

        for (tabId in candidates) {
            if (sessionCache.size <= maxEntries) break
            val oldSession = sessionCache.remove(tabId) ?: continue
            try {
                oldSession.setActive(false)
                oldSession.close()
            } catch (_: Exception) {
            }
            tabs.firstOrNull { it.id == tabId }?.hasLoadedOnce = false
        }
    }

    private fun createNewTab(url: String = HOME_URL) {
        tabs.add(
            BrowserTab(
                id = nextTabId++,
                url = url,
                title = if (isHomeUrl(url)) "Trang chủ" else "Tab mới",
                lastUsedAt = SystemClock.elapsedRealtime()
            )
        )
        switchToTab(tabs.lastIndex)
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val removed = tabs.removeAt(index)
        sessionCache.remove(removed.id)?.let {
            try {
                it.setActive(false)
                it.close()
            } catch (_: Exception) {
            }
        }
        deleteTabStorage(removed.id)

        if (tabs.isEmpty()) {
            tabs.add(BrowserTab(id = nextTabId++, url = HOME_URL, title = "Trang chủ"))
            switchToTab(0)
            return
        }

        val nextIndex = when {
            index < activeTabIndex -> activeTabIndex - 1
            index == activeTabIndex -> index.coerceAtMost(tabs.lastIndex)
            else -> activeTabIndex
        }
        switchToTab(nextIndex)
    }

    private fun showTabsDialog() {
        tabsDialog?.dismiss()

        val dp = resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()

        val panelBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = px(22f).toFloat()
            setColor(Color.argb(246, 255, 255, 255))
            setStroke(px(1.2f).coerceAtLeast(1), Color.argb(210, 224, 229, 236))
        }

        val rootCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            setPadding(px(14f), px(14f), px(14f), px(10f))
        }

        val tvHeader = TextView(this).apply {
            text = "Tabs (${tabs.size})"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1A1C1E"))
            setPadding(px(4f), 0, px(4f), px(10f))
        }
        rootCard.addView(tvHeader)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(container)
        rootCard.addView(scroll)

        val dialog = AlertDialog.Builder(this)
            .setView(rootCard)
            .create()

        tabs.forEachIndexed { idx, tab ->
            val isActive = idx == activeTabIndex
            val rowBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = px(15f).toFloat()
                setColor(if (isActive) Color.parseColor("#F4F7FB") else Color.WHITE)
                setStroke(
                    px(1f).coerceAtLeast(1),
                    if (isActive) Color.parseColor("#B8C9E8") else Color.parseColor("#E3E8EF")
                )
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    elevation = px(2f).toFloat()
                }
                setPadding(px(10f), px(9f), px(6f), px(9f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx < tabs.lastIndex) bottomMargin = px(8f)
                }
                setOnClickListener {
                    dialog.dismiss()
                    switchToTab(idx)
                }
            }

            val faviconFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(px(34f), px(34f)).apply {
                    rightMargin = px(10f)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#F1F3F4"))
                    setStroke(px(1f).coerceAtLeast(1), Color.parseColor("#DFE3E8"))
                }
            }

            val ivLogo = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                val pad = px(6f)
                setPadding(pad, pad, pad, pad)
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            faviconFrame.addView(ivLogo)
            loadFavicon(tab.url, ivLogo)

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val statusPrefix = if (isActive) "[Đang mở] " else ""
            val tvTitle = TextView(this).apply {
                text = "$statusPrefix${idx + 1}. ${tab.title.take(38)}"
                textSize = 13.5f
                setTypeface(typeface, if (isActive) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(Color.parseColor("#1A1C1E"))
                maxLines = 1
            }

            val urlScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = px(2f) }
            }

            val tvUrl = TextView(this).apply {
                text = toDisplayUrl(tab.url)
                textSize = 12f
                setTextColor(Color.parseColor("#5F6368"))
                maxLines = 1
                setSingleLine(true)
            }
            urlScroll.addView(tvUrl)

            textCol.addView(tvTitle)
            textCol.addView(urlScroll)

            val btnCloseTab = TextView(this).apply {
                text = "✕"
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#5F6368"))
                gravity = Gravity.CENTER
                minWidth = px(36f)
                setPadding(px(8f), px(6f), px(8f), px(6f))
                contentDescription = "Đóng tab ${idx + 1}"
                setOnClickListener {
                    dialog.dismiss()
                    closeTab(idx)
                    if (tabs.size > 1 || !isHomeUrl(tabs.firstOrNull()?.url)) {
                        showTabsDialog()
                    }
                }
            }

            row.addView(faviconFrame)
            row.addView(textCol)
            row.addView(btnCloseTab)
            container.addView(row)
        }

        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, px(12f), 0, px(2f))
        }

        fun makeActionBtn(label: String, isPrimary: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (isPrimary) Color.WHITE else Color.parseColor("#1A73E8"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = px(12f).toFloat()
                if (isPrimary) {
                    setColor(Color.parseColor("#1A73E8"))
                } else {
                    setColor(Color.parseColor("#F1F5FB"))
                    setStroke(px(1f).coerceAtLeast(1), Color.parseColor("#D5E1F5"))
                }
            }
            setPadding(px(12f), px(8f), px(12f), px(8f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = px(8f) }
            setOnClickListener { onClick() }
        }

        actionBar.addView(makeActionBtn("Giải phóng nền", false) {
            trimBackgroundSessions(keepCount = 1)
            Toast.makeText(this, "Đã giải phóng tab nền ít dùng.", Toast.LENGTH_SHORT).show()
        })
        actionBar.addView(makeActionBtn("Tab mới", true) {
            dialog.dismiss()
            createNewTab(HOME_URL)
        })
        rootCard.addView(actionBar)

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    dialog.window?.decorView?.setRenderEffect(
                        RenderEffect.createBlurEffect(6f, 6f, Shader.TileMode.CLAMP)
                    )
                } catch (_: Exception) {
                }
            }
        }
        dialog.setOnDismissListener {
            if (tabsDialog === dialog) tabsDialog = null
        }
        tabsDialog = dialog
        dialog.show()
    }

    private fun closeAllSessions() {
        try {
            geckoView.releaseSession()
        } catch (_: Exception) {
        }
        sessionCache.values.forEach {
            try {
                it.setActive(false)
                it.close()
            } catch (_: Exception) {
            }
        }
        sessionCache.clear()
        clearActiveSnapshotCache()
        session = null
    }

    private fun enqueueDownload(url: String, mimeType: String? = null) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Toast.makeText(this, "Liên kết không hỗ trợ tải trực tiếp.", Toast.LENGTH_SHORT).show()
            return
        }

        val cleanUrl = url.substringBefore("?").substringBefore("#")
        val ext = MimeTypeMap.getFileExtensionFromUrl(cleanUrl)?.lowercase()
        val guessedMime = mimeType?.substringBefore(";")?.trim()
            ?: ext?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
            ?: "application/octet-stream"
        val fileName = URLUtil.guessFileName(url, null, guessedMime)

        val legacyFile = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            File(dir, fileName)
        } else {
            null
        }

        val item = DownloadItem(
            id = nextDownloadId++,
            url = url,
            fileName = fileName,
            mimeType = guessedMime,
            file = legacyFile,
            downloadedBytes = legacyFile?.takeIf { it.exists() }?.length() ?: 0L
        )

        synchronized(downloads) {
            downloads[item.id] = item
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            item.state = DownloadState.PAUSED
            pendingDownloadItem = item
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_STORAGE_PERMISSION
            )
            updateDownloadBarUi()
            return
        }

        startDownloadWorker(item)
        startDownloadPolling()
        Toast.makeText(this, "Đang tải: $fileName", Toast.LENGTH_SHORT).show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_STORAGE_PERMISSION) {
            val pending = pendingDownloadItem
            pendingDownloadItem = null
            if (pending == null) return

            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, pending.fileName)
                pending.file = outFile
                pending.downloadedBytes = if (outFile.exists()) outFile.length() else 0L
                startDownloadWorker(pending)
                startDownloadPolling()
                Toast.makeText(this, "Đang tải: ${pending.fileName}", Toast.LENGTH_SHORT).show()
            } else {
                pending.state = DownloadState.FAILED
                updateDownloadBarUi()
                Toast.makeText(this, "Cần quyền lưu trữ để tải vào Downloads.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openPublicOutputStream(
        item: DownloadItem,
        append: Boolean
    ): Pair<OutputStream?, Uri?> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = contentResolver
            var uri = item.contentUri
            if (uri == null || !append) {
                if (uri != null) {
                    resolver.delete(uri, null, null)
                }
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, item.fileName)
                    put(MediaStore.Downloads.MIME_TYPE, item.mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                item.contentUri = uri
            }
            val targetUri = uri ?: return Pair(null, null)
            val mode = if (append) "wa" else "w"
            Pair(resolver.openOutputStream(targetUri, mode), targetUri)
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            val outFile = item.file ?: File(dir, item.fileName).also { item.file = it }
            Pair(FileOutputStream(outFile, append), null)
        }
    }

    private fun publishMediaStoreDownload(item: DownloadItem, completed: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val uri = item.contentUri ?: return
        try {
            if (completed) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                contentResolver.update(uri, values, null, null)
            } else if (item.state == DownloadState.CANCELLED) {
                contentResolver.delete(uri, null, null)
                item.contentUri = null
            }
        } catch (_: Exception) {
        }
    }

    private fun startDownloadWorker(item: DownloadItem) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            item.state = DownloadState.PAUSED
            pendingDownloadItem = item
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_STORAGE_PERMISSION
            )
            return
        }

        if (activeWorkers.putIfAbsent(item.id, true) != null) return
        item.pauseFlag.set(false)
        item.cancelFlag.set(false)
        item.state = DownloadState.RUNNING

        downloadExecutor.execute {
            var conn: HttpURLConnection? = null
            var input: InputStream? = null
            var output: OutputStream? = null
            try {
                var existingBytes = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    item.file?.takeIf { it.exists() }?.length() ?: 0L
                } else {
                    item.downloadedBytes.coerceAtLeast(0L)
                }

                val urlObj = URL(item.url)
                conn = (urlObj.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 20000
                    instanceFollowRedirects = true
                    if (existingBytes > 0L) {
                        setRequestProperty("Range", "bytes=$existingBytes-")
                    }
                }
                conn.connect()

                val code = conn.responseCode
                val appendMode = (code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L)
                if (!appendMode) {
                    existingBytes = 0L
                }

                val contentLength = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                item.totalBytes = if (contentLength > 0L) existingBytes + contentLength else -1L
                item.downloadedBytes = existingBytes

                val (outStream, _) = openPublicOutputStream(item, appendMode)
                if (outStream == null) {
                    item.state = DownloadState.FAILED
                    return@execute
                }
                output = outStream
                input = conn.inputStream

                val buffer = ByteArray(16 * 1024)
                var lastTick = SystemClock.elapsedRealtime()
                var lastBytes = item.downloadedBytes

                while (true) {
                    if (item.cancelFlag.get()) {
                        item.state = DownloadState.CANCELLED
                        break
                    }
                    if (item.pauseFlag.get()) {
                        item.state = DownloadState.PAUSED
                        break
                    }

                    val read = input.read(buffer)
                    if (read == -1) {
                        item.state = DownloadState.COMPLETED
                        break
                    }

                    output.write(buffer, 0, read)
                    item.downloadedBytes += read

                    val now = SystemClock.elapsedRealtime()
                    val dt = now - lastTick
                    if (dt >= 500L) {
                        item.speedKBs = ((item.downloadedBytes - lastBytes) * 1000.0) / (dt * 1024.0)
                        lastBytes = item.downloadedBytes
                        lastTick = now
                    }
                }
                output.flush()
                publishMediaStoreDownload(item, item.state == DownloadState.COMPLETED)
            } catch (_: Exception) {
                if (!item.cancelFlag.get() && !item.pauseFlag.get()) {
                    item.state = DownloadState.FAILED
                }
            } finally {
                item.speedKBs = 0.0
                try { output?.close() } catch (_: Exception) {}
                try { input?.close() } catch (_: Exception) {}
                conn?.disconnect()
                activeWorkers.remove(item.id)
                if (item.state == DownloadState.CANCELLED) {
                    item.file?.let { if (it.exists()) it.delete() }
                    publishMediaStoreDownload(item, false)
                }
                uiHandler.post { updateDownloadBarUi() }
            }
        }
    }

    private fun pauseDownload(item: DownloadItem) {
        item.pauseFlag.set(true)
        item.state = DownloadState.PAUSED
        updateDownloadBarUi()
    }

    private fun resumeDownload(item: DownloadItem) {
        if (item.state == DownloadState.PAUSED || item.state == DownloadState.FAILED) {
            startDownloadWorker(item)
            startDownloadPolling()
        }
    }

    private fun cancelDownload(item: DownloadItem) {
        item.cancelFlag.set(true)
        item.pauseFlag.set(false)
        item.state = DownloadState.CANCELLED
        item.file?.let { if (it.exists()) it.delete() }
        publishMediaStoreDownload(item, false)
        updateDownloadBarUi()
    }

    private fun openDownloadedFile(item: DownloadItem) {
        if (item.state != DownloadState.COMPLETED) {
            Toast.makeText(this, "Tệp chưa tải xong hoặc không tồn tại.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri: Uri = item.contentUri ?: run {
                val file = item.file ?: return@run null
                if (!file.exists()) return@run null
                FileProvider.getUriForFile(
                    this,
                    "${applicationContext.packageName}.fileprovider",
                    file
                )
            } ?: run {
                Toast.makeText(this, "Không tìm thấy tệp đã lưu.", Toast.LENGTH_SHORT).show()
                return
            }

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, item.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Không có ứng dụng phù hợp để mở tệp này.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDownloadsTabDialog() {
        val list = synchronized(downloads) { downloads.values.toList().reversed() }
        if (list.isEmpty()) {
            Toast.makeText(this, "Chưa có tệp nào trong tab Tải về.", Toast.LENGTH_SHORT).show()
            return
        }

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val cardBg = Color.parseColor("#F1F3F4")
        val titleColor = Color.parseColor("#202124")
        val subColor = Color.parseColor("#5F6368")
        val accentColor = Color.parseColor("#1A73E8")

        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(10), px(14), px(10))
        }
        scroll.addView(container)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Tải về (${list.size})")
            .setView(scroll)
            .setNeutralButton("Dọn mục xong/hủy") { _, _ ->
                synchronized(downloads) {
                    downloads.entries.removeIf {
                        it.value.state == DownloadState.COMPLETED ||
                            it.value.state == DownloadState.CANCELLED
                    }
                }
                updateDownloadBarUi()
            }
            .setNegativeButton("Đóng", null)
            .create()

        val refreshRows = mutableListOf<() -> Unit>()

        list.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(cardBg)
                setPadding(px(12), px(10), px(12), px(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = px(10) }
            }

            val tvName = TextView(this).apply {
                text = item.fileName
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(titleColor)
                maxLines = 2
            }

            val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    px(6)
                ).apply { topMargin = px(6) }
            }

            val tvInfo = TextView(this).apply {
                textSize = 12f
                setTextColor(subColor)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = px(4) }
            }

            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = px(6) }
            }

            fun makeBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(accentColor)
                setPadding(0, px(4), px(16), px(4))
                setOnClickListener { onClick() }
            }

            val btnToggle = makeBtn("") {
                if (item.state == DownloadState.RUNNING) pauseDownload(item) else resumeDownload(item)
                refreshRows.forEach { it() }
            }
            val btnOpen = makeBtn("Mở tệp") {
                openDownloadedFile(item)
                dialog.dismiss()
            }
            val btnCancel = makeBtn("Hủy") {
                cancelDownload(item)
                refreshRows.forEach { it() }
            }

            actions.addView(btnToggle)
            actions.addView(btnOpen)
            actions.addView(btnCancel)

            val bindRow = {
                val remainText = if (item.totalBytes > 0L) {
                    formatSize((item.totalBytes - item.downloadedBytes).coerceAtLeast(0L))
                } else {
                    "--"
                }
                val pct = if (item.totalBytes > 0L) {
                    ((item.downloadedBytes * 100L) / item.totalBytes).toInt().coerceIn(0, 100)
                } else {
                    0
                }

                pb.isIndeterminate = item.state == DownloadState.RUNNING && item.totalBytes <= 0L
                pb.progress = if (item.state == DownloadState.COMPLETED) 100 else pct

                val statusText = when (item.state) {
                    DownloadState.RUNNING -> String.format(Locale.US, "Đang tải (%.1f KB/s)", item.speedKBs)
                    DownloadState.PAUSED -> "Tạm dừng"
                    DownloadState.COMPLETED -> "Hoàn tất"
                    DownloadState.CANCELLED -> "Đã hủy"
                    DownloadState.FAILED -> "Lỗi"
                }

                tvInfo.text = "$statusText • Đã tải: ${formatSize(item.downloadedBytes)} • Còn lại: $remainText" +
                    if (item.totalBytes > 0L) " ($pct%)" else ""

                btnToggle.visibility = if (item.state == DownloadState.RUNNING ||
                    item.state == DownloadState.PAUSED ||
                    item.state == DownloadState.FAILED
                ) View.VISIBLE else View.GONE
                btnToggle.text = if (item.state == DownloadState.RUNNING) "Tạm dừng" else "Tiếp tục"

                btnOpen.visibility = if (item.state == DownloadState.COMPLETED) View.VISIBLE else View.GONE
                btnCancel.visibility = if (item.state == DownloadState.RUNNING ||
                    item.state == DownloadState.PAUSED
                ) View.VISIBLE else View.GONE
            }

            bindRow()
            refreshRows.add(bindRow)

            card.addView(tvName)
            card.addView(pb)
            card.addView(tvInfo)
            card.addView(actions)
            container.addView(card)
        }

        dialog.show()
    }

    private fun hasActiveDownloads(): Boolean = synchronized(downloads) {
        downloads.values.any { it.state == DownloadState.RUNNING }
    }

    private fun startDownloadPolling() {
        if (!isPollingDownloads) {
            isPollingDownloads = true
            uiHandler.removeCallbacks(downloadPollRunnable)
            uiHandler.post(downloadPollRunnable)
        }
    }

    private fun stopDownloadPolling() {
        isPollingDownloads = false
        uiHandler.removeCallbacks(downloadPollRunnable)
    }

    private fun formatSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    private fun updateDownloadBarUi() {
        if (isFullscreen || isBarsAutoHidden) {
            downloadStatusBar.visibility = View.GONE
            return
        }
        val current = synchronized(downloads) {
            downloads.values.lastOrNull {
                it.state == DownloadState.RUNNING || it.state == DownloadState.PAUSED
            }
        }
        if (current == null) {
            downloadStatusBar.visibility = View.GONE
            return
        }

        downloadStatusBar.visibility = View.VISIBLE
        tvDownloadTitle.text = current.fileName
        val speedText = if (current.state == DownloadState.RUNNING) {
            String.format(Locale.US, "%.1f KB/s", current.speedKBs)
        } else {
            "Tạm dừng"
        }
        val downloadedText = formatSize(current.downloadedBytes)

        if (current.totalBytes > 0L) {
            val remaining = (current.totalBytes - current.downloadedBytes).coerceAtLeast(0L)
            val pct = ((current.downloadedBytes * 100L) / current.totalBytes).toInt().coerceIn(0, 100)
            pbDownload.isIndeterminate = false
            pbDownload.progress = pct
            tvDownloadMeta.text = "$speedText • Đã tải: $downloadedText • Còn lại: ${formatSize(remaining)} ($pct%)"
        } else {
            pbDownload.isIndeterminate = current.state == DownloadState.RUNNING
            tvDownloadMeta.text = "$speedText • Đã tải: $downloadedText • Còn lại: --"
        }
    }

    private fun createGeckoSession(desktopMode: Boolean): GeckoSession {
        val settings = GeckoSessionSettings.Builder()
            .userAgentMode(
                if (desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            )
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .build()

        return GeckoSession(settings).apply {
            navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLocationChange(
                    session: GeckoSession,
                    url: String?,
                    perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                    hasUserGesture: Boolean
                ) {
                    if (url.isNullOrBlank() || url == "about:blank") return
                    val tab = tabs.firstOrNull { sessionCache[it.id] === session } ?: currentTabOrNull() ?: return
                    tab.url = url
                    tab.lastUsedAt = SystemClock.elapsedRealtime()
                    if (session === this@MainActivity.session && !etUrl.hasFocus()) {
                        etUrl.setText(toDisplayUrl(url))
                    }
                    if (tab.id == currentTabOrNull()?.id && !isHomeUrl(url)) {
                        prefs.edit().putString(KEY_LAST_URL, url).apply()
                    }
                    saveTabsToDisk()
                }

                override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                    if (session === this@MainActivity.session) {
                        this@MainActivity.canGoBack = canGoBack
                    }
                }

                override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                    if (session === this@MainActivity.session) {
                        this@MainActivity.canGoForward = canGoForward
                    }
                }

                override fun onLoadRequest(
                    session: GeckoSession,
                    request: GeckoSession.NavigationDelegate.LoadRequest
                ): GeckoResult<AllowOrDeny>? {
                    val uri = request.uri
                    if (uri.startsWith("http://") || uri.startsWith("https://") || isHomeUrl(uri)) {
                        return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                    }
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                        GeckoResult.fromValue(AllowOrDeny.DENY)
                    } catch (_: Exception) {
                        GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                }

                override fun onLoadError(
                    session: GeckoSession,
                    uri: String?,
                    error: WebRequestError
                ): GeckoResult<String>? {
                    val html = """
                        <html><body style='font-family:sans-serif;text-align:center;padding:40px;'>
                        <h3>Không thể tải trang web</h3>
                        <p style='color:#666;'>Vui lòng kiểm tra kết nối mạng và thử lại.</p>
                        </body></html>
                    """.trimIndent()
                    return GeckoResult.fromValue("data:text/html;charset=utf-8," + Uri.encode(html))
                }
            }

            progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    if (url == "about:blank") return
                    val tab = tabs.firstOrNull { sessionCache[it.id] === session } ?: currentTabOrNull() ?: return
                    tab.url = url
                    if (session === this@MainActivity.session) {
                        if (!etUrl.hasFocus()) {
                            etUrl.setText(toDisplayUrl(url))
                        }
                        progressBar.progress = 0
                        progressBar.visibility = View.VISIBLE
                    }
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    val tab = tabs.firstOrNull { sessionCache[it.id] === session }
                    tab?.hasLoadedOnce = true
                    if (session === this@MainActivity.session) {
                        progressBar.visibility = View.GONE
                        scheduleHideSnapshot(220L)
                        uiHandler.postDelayed({ captureCurrentTabSnapshot(tab) }, 600L)
                    }
                    saveTabsToDisk()
                }

                override fun onProgressChange(session: GeckoSession, progress: Int) {
                    if (session === this@MainActivity.session) {
                        progressBar.progress = progress
                        if (progress >= 65) {
                            scheduleHideSnapshot(250L)
                        }
                        if (progress >= 100) {
                            progressBar.visibility = View.GONE
                        }
                    }
                }
            }

            contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    val tab = tabs.firstOrNull { sessionCache[it.id] === session } ?: currentTabOrNull() ?: return
                    tab.title = if (isHomeUrl(tab.url)) {
                        "Trang chủ"
                    } else {
                        title?.takeIf { it.isNotBlank() } ?: "Tab mới"
                    }
                    saveTabsToDisk()
                }

                override fun onExternalResponse(
                    session: GeckoSession,
                    response: org.mozilla.geckoview.WebResponse
                ) {
                    enqueueDownload(response.uri, response.headers["Content-Type"])
                }
            }
        }
    }

    private fun updateTabButtonBadge() {
        val count = tabs.size.coerceAtMost(99)
        val icon = ContextCompat.getDrawable(this, R.drawable.ic_tabs) ?: return
        btnTabs.setImageDrawable(LayerDrawable(arrayOf(icon)))
        btnTabs.contentDescription = "Tab ($count)"
    }

    private fun loadUrlOrSearch(input: String) {
        if (input.isEmpty()) return
        val target = when {
            input == HOME_DISPLAY_URL -> HOME_URL
            input.startsWith("http://") || input.startsWith("https://") || isHomeUrl(input) -> input
            input.contains(".") && !input.contains(" ") -> "https://$input"
            else -> {
                val query = try {
                    URLEncoder.encode(input, "UTF-8")
                } catch (_: UnsupportedEncodingException) {
                    input
                }
                "${currentSearchEnginePrefix()}$query"
            }
        }
        val tab = currentTab()
        tab.url = target
        tab.hasLoadedOnce = true
        etUrl.setText(toDisplayUrl(target))
        saveTabsToDisk()
        session?.loadUri(target)
    }

    private fun translateCurrentPage() {
        val url = currentTab().url
        if (url.isEmpty() || isHomeUrl(url)) {
            Toast.makeText(this, "Trang chủ đã dùng Tiếng Việt.", Toast.LENGTH_SHORT).show()
            return
        }
        if (url.contains("translate.google.com")) {
            Toast.makeText(this, "Trang này đang được dịch rồi!", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val encodedUrl = URLEncoder.encode(url, "UTF-8")
            val translateUrl = "https://translate.google.com/translate?sl=auto&tl=vi&u=$encodedUrl"
            session?.loadUri(translateUrl)
            Toast.makeText(this, "Đang dịch sang Tiếng Việt...", Toast.LENGTH_SHORT).show()
        } catch (_: UnsupportedEncodingException) {
            Toast.makeText(this, "Lỗi mã hóa URL!", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("unused")
    private fun saveBookmark() {
        val url = currentTab().url
        if (url.isEmpty() || isHomeUrl(url)) return
        val bookmarks = prefs.getStringSet(KEY_BOOKMARKS, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (bookmarks.add(url)) {
            prefs.edit().putStringSet(KEY_BOOKMARKS, bookmarks).apply()
        }
    }

    @Suppress("unused")
    private fun showBookmarksDialog() {
        val bookmarks = prefs.getStringSet(KEY_BOOKMARKS, emptySet()).orEmpty()
        if (bookmarks.isEmpty()) return
        val items = bookmarks.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Dấu trang đã lưu")
            .setItems(items) { _, which ->
                currentTab().url = items[which]
                session?.loadUri(items[which])
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun applyDefaultChromeStyle() {
        val iconColor = Color.parseColor("#3C4043")
        val tintList = ColorStateList.valueOf(iconColor)

        rootLayout.setBackgroundColor(Color.parseColor("#FFFFFF"))
        geckoView.setBackgroundColor(Color.parseColor("#FFFFFF"))
        topBar.setBackgroundColor(Color.parseColor("#F1F3F4"))
        bottomBar.setBackgroundColor(Color.parseColor("#F1F3F4"))
        downloadStatusBar.setBackgroundColor(Color.parseColor("#E8EAED"))
        tvDownloadTitle.setTextColor(Color.parseColor("#202124"))
        tvDownloadMeta.setTextColor(Color.parseColor("#5F6368"))
        etUrl.setBackgroundResource(R.drawable.bg_url_bar_light)
        etUrl.setTextColor(Color.parseColor("#202124"))
        etUrl.setHintTextColor(Color.parseColor("#5F6368"))

        themedIcons.forEach { btn ->
            ImageViewCompat.setImageTintList(btn, tintList)
        }
        updateTabButtonBadge()
    }

    private fun confirmExitApp() {
        exitDialog?.dismiss()

        val activeDownloads = synchronized(downloads) {
            downloads.values.count { it.state == DownloadState.RUNNING }
        }
        val message = if (activeDownloads > 0) {
            "Đang có $activeDownloads tệp tải xuống. Bạn có chắc muốn thoát ứng dụng không?"
        } else {
            "Bạn có chắc muốn thoát Lite Browser không?"
        }

        val dp = resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()

        val redColor = Color.parseColor(EXIT_RED_COLOR)

        val panelBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = px(22f).toFloat()
            setColor(Color.argb(248, 255, 255, 255))
            setStroke(px(1.2f).coerceAtLeast(1), Color.argb(220, 243, 214, 214))
        }

        val rootCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                elevation = px(12f).toFloat()
            }
            setPadding(px(18f), px(16f), px(18f), px(14f))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val badgeBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#FFF2F2"))
            setStroke(px(1f).coerceAtLeast(1), Color.parseColor("#FFD6D6"))
        }

        val tvBadge = TextView(this).apply {
            text = "!"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(redColor)
            gravity = Gravity.CENTER
            background = badgeBg
            layoutParams = LinearLayout.LayoutParams(px(30f), px(30f)).apply {
                rightMargin = px(10f)
            }
        }

        val tvTitle = TextView(this).apply {
            text = "Thoát ứng dụng"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1A1C1E"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        headerRow.addView(tvBadge)
        headerRow.addView(tvTitle)
        rootCard.addView(headerRow)

        val tvMessage = TextView(this).apply {
            text = message
            textSize = 14f
            setTextColor(Color.parseColor("#4A4E54"))
            setLineSpacing(px(3f).toFloat(), 1.15f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = px(12f)
            }
        }
        rootCard.addView(tvMessage)

        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = px(18f)
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setView(rootCard)
            .create()

        val btnStay = TextView(this).apply {
            text = "Ở lại"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1A73E8"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = px(12f).toFloat()
                setColor(Color.parseColor("#F1F5FB"))
                setStroke(px(1f).coerceAtLeast(1), Color.parseColor("#D5E1F5"))
            }
            setPadding(px(16f), px(9f), px(16f), px(9f))
            setOnClickListener { dialog.dismiss() }
        }

        val btnExit = TextView(this).apply {
            text = "Thoát"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = px(12f).toFloat()
                setColor(redColor)
                setStroke(px(1f).coerceAtLeast(1), Color.parseColor("#E04343"))
            }
            setPadding(px(18f), px(9f), px(18f), px(9f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = px(10f)
            }
            setOnClickListener {
                dialog.dismiss()
                val current = currentTabOrNull()
                captureCurrentTabSnapshot(current)
                saveTabsToDisk()
                current?.url?.takeIf { isSupportedUrl(it) && !isHomeUrl(it) }?.let {
                    prefs.edit().putString(KEY_LAST_URL, it).apply()
                }
                stopDownloadPolling()
                downloads.values.forEach { it.pauseFlag.set(true) }
                downloadExecutor.shutdownNow()
                closeAllSessions()
                finishAffinity()
            }
        }

        actionBar.addView(btnStay)
        actionBar.addView(btnExit)
        rootCard.addView(actionBar)

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    dialog.window?.decorView?.setRenderEffect(
                        RenderEffect.createBlurEffect(6f, 6f, Shader.TileMode.CLAMP)
                    )
                } catch (_: Exception) {
                }
            }
        }
        dialog.setOnDismissListener {
            if (exitDialog === dialog) exitDialog = null
        }
        exitDialog = dialog
        dialog.show()
    }

    private fun showPopupMenu(anchor: View) {
        activePopup?.dismiss()
        activePopup = null

        val tab = currentTab()
        val dp = resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()

        val items = listOf(
            0 to "Trang chủ",
            9 to "Menu trang web VN",
            10 to "Công cụ tìm kiếm",
            1 to "Tab mới",
            2 to "Đóng tab hiện tại",
            4 to "Tải về",
            7 to "Dịch trang web",
            8 to if (tab.isDesktopMode) "Chế độ di động" else "Chế độ máy tính",
            12 to "Thoát ứng dụng"
        )

        val cornerRadius = px(20f).toFloat()
        val strokePx = px(1.5f).coerceAtLeast(1)

        val containerBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.argb(238, 255, 255, 255),
                Color.argb(216, 245, 248, 252),
                Color.argb(232, 255, 255, 255)
            )
        ).apply {
            shape = GradientDrawable.RECTANGLE
            this.cornerRadius = cornerRadius
            setStroke(strokePx, Color.argb(210, 255, 255, 255))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(10f), px(10f), px(10f), px(10f))
            background = containerBg
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        val popupWidth = (resources.displayMetrics.widthPixels * 0.68f).toInt()
        val animatedRows = mutableListOf<Triple<View, GradientDrawable, Boolean>>()
        val exitRedColor = Color.parseColor(EXIT_RED_COLOR)
        val liquidTextColor = Color.parseColor("#1A1C1E")

        items.forEachIndexed { index, (id, label) ->
            val isExitItem = id == 12
            val itemBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                this.cornerRadius = px(14f).toFloat()
                if (isExitItem) {
                    setColor(Color.argb(185, 255, 255, 255))
                    setStroke(strokePx, Color.argb(160, 255, 82, 82))
                } else {
                    setColor(Color.argb(185, 255, 255, 255))
                    setStroke(strokePx, Color.argb(190, 255, 255, 255))
                }
            }

            val row = TextView(this).apply {
                text = label
                textSize = 14f
                minHeight = px(44f)
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(if (isExitItem) exitRedColor else liquidTextColor)
                setPadding(px(14f), px(10f), px(14f), px(10f))
                background = itemBg
                translationX = -px(24f).toFloat()
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                if (isExitItem) {
                    val exitIconRes = resources.getIdentifier("ic_exit", "drawable", packageName)
                        .takeIf { it != 0 } ?: android.R.drawable.ic_lock_power_off
                    ContextCompat.getDrawable(this@MainActivity, exitIconRes)?.mutate()?.let { raw ->
                        val wrapped = DrawableCompat.wrap(raw).mutate()
                        DrawableCompat.setTint(wrapped, exitRedColor)
                        wrapped.setBounds(0, 0, px(18f), px(18f))
                        compoundDrawablePadding = px(10f)
                        setCompoundDrawables(wrapped, null, null, null)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index < items.lastIndex) bottomMargin = px(7f)
                }
                tag = id
            }

            container.addView(row)
            animatedRows.add(Triple(row, itemBg, isExitItem))
        }

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            background = containerBg
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            addView(
                container,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val displayHeight = resources.displayMetrics.heightPixels
        val rootLoc = IntArray(2)
        val bottomLoc = IntArray(2)
        rootLayout.getLocationInWindow(rootLoc)

        val topBarHeight = topBar.height.takeIf { it > 0 } ?: px(56f)
        val topLimit = rootLoc[1] + topBarHeight + px(12f)

        val bottomTop = if (!isFullscreen && bottomBar.visibility == View.VISIBLE && bottomBar.height > 0) {
            bottomBar.getLocationInWindow(bottomLoc)
            bottomLoc[1].takeIf { it > topLimit + px(180f) } ?: (displayHeight - px(72f))
        } else {
            displayHeight - px(24f)
        }

        val maxAvailableHeight = (bottomTop - topLimit - px(8f))
            .coerceAtLeast((displayHeight * 0.45f).toInt())

        val innerWidthSpec = View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY)
        val unspecifiedSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        container.measure(innerWidthSpec, unspecifiedSpec)

        val minReasonableHeight = (items.size * px(46f)).coerceAtMost(maxAvailableHeight)
        val popupHeight = container.measuredHeight
            .coerceIn(minReasonableHeight.coerceAtLeast(px(220f)), maxAvailableHeight)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                window.decorView.setRenderEffect(
                    RenderEffect.createBlurEffect(10f, 10f, Shader.TileMode.CLAMP)
                )
            } catch (_: Exception) {
            }
        }

        val animStyleRes = resources.getIdentifier("BrowserPopupMenuAnim", "style", packageName)
        val popup = PopupWindow(scroll, popupWidth, popupHeight, true).apply {
            if (animStyleRes != 0) {
                animationStyle = animStyleRes
            }
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isClippingEnabled = true
            elevation = px(10f).toFloat()
            setOnDismissListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try {
                        window.decorView.setRenderEffect(null)
                    } catch (_: Exception) {
                    }
                }
                if (activePopup === this) activePopup = null
            }
        }
        activePopup = popup

        animatedRows.forEach { (row, _, _) ->
            val id = row.tag as Int
            row.setOnClickListener {
                popup.dismiss()
                when (id) {
                    0 -> loadUrlOrSearch(HOME_URL)
                    9 -> showHomeSitesMenuDialog()
                    10 -> showSearchEngineDialog()
                    1 -> createNewTab(HOME_URL)
                    2 -> closeTab(activeTabIndex)
                    4 -> showDownloadsTabDialog()
                    7 -> translateCurrentPage()
                    8 -> {
                        tab.isDesktopMode = !tab.isDesktopMode
                        tab.hasLoadedOnce = false
                        sessionCache.remove(tab.id)?.let {
                            try {
                                it.setActive(false)
                                it.close()
                            } catch (_: Exception) {
                            }
                        }
                        switchToTab(activeTabIndex)
                    }
                    12 -> confirmExitApp()
                }
            }
        }

        val anchorLoc = IntArray(2)
        anchor.getLocationInWindow(anchorLoc)
        val xPos = (anchorLoc[0] + anchor.width - popupWidth - px(4f))
            .coerceAtLeast(rootLoc[0] + px(8f))
        val yPos = (bottomTop - popupHeight - px(8f))
            .coerceAtLeast(topLimit)

        popup.showAtLocation(rootLayout, Gravity.NO_GRAVITY, xPos, yPos)

        animatedRows.forEachIndexed { i, (row, bg, isExitItem) ->
            val startDelay = i * 24L
            row.animate()
                .translationX(0f)
                .setStartDelay(startDelay)
                .setDuration(200L)
                .start()

            ValueAnimator.ofFloat(0f, 1f).apply {
                this.startDelay = startDelay + 30L
                duration = 320L
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    val strokeAlpha = if (isExitItem) {
                        (140 + (115 * t)).toInt().coerceIn(0, 255)
                    } else {
                        (150 + (105 * t)).toInt().coerceIn(0, 255)
                    }
                    val strokeColor = if (isExitItem) {
                        Color.argb(strokeAlpha, 255, 82, 82)
                    } else {
                        Color.argb(strokeAlpha, 255, 255, 255)
                    }
                    bg.setStroke(strokePx, strokeColor)
                    bg.setColor(
                        Color.argb(
                            (175 + (45 * t)).toInt().coerceIn(0, 255),
                            255,
                            255,
                            255
                        )
                    )
                }
                start()
            }
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        currentFocus?.windowToken?.let { token ->
            imm?.hideSoftInputFromWindow(token, 0)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isFullscreen) {
            setFullscreen(false)
        } else if (isBarsAutoHidden) {
            setChromeBarsVisible(true)
        } else if (canGoBack) {
            session?.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        activePopup?.dismiss()
        activePopup = null
        exitDialog?.dismiss()
        exitDialog = null
        tabsDialog?.dismiss()
        tabsDialog = null
        homeSitesDialog?.dismiss()
        homeSitesDialog = null
        uiHandler.removeCallbacks(surfaceRecoveryRunnable)
        uiHandler.removeCallbacks(hideSnapshotRunnable)
        uiHandler.removeCallbacks(preloadBackgroundRunnable)
        stopDownloadPolling()
        downloads.values.forEach { it.pauseFlag.set(true) }
        downloadExecutor.shutdownNow()
        closeAllSessions()
        super.onDestroy()
    }
}
