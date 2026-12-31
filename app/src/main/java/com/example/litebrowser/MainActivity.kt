package com.example.litebrowser

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.ImageViewCompat
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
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
        var title: String = "Tab mới",
        var isDesktopMode: Boolean = false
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
    private lateinit var btnExitFullscreen: ImageButton
    private lateinit var etUrl: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var btnTabs: ImageButton
    private lateinit var prefs: SharedPreferences

    private lateinit var themedIcons: List<ImageButton>
    private var session: GeckoSession? = null
    private var pendingSurfaceRecovery = false
    private var darkExtensionPort: WebExtension.Port? = null

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = 0
    private var nextTabId = 1L

    private val downloadExecutor = Executors.newCachedThreadPool()
    private val downloads = LinkedHashMap<Long, DownloadItem>()
    private val activeWorkers = ConcurrentHashMap<Long, Boolean>()
    private var pendingDownloadItem: DownloadItem? = null
    private var nextDownloadId = 1L

    private val uiHandler = Handler(Looper.getMainLooper())
    private var isPollingDownloads = false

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
        val savedUrl = prefs.getString(KEY_LAST_URL, currentTab().url).orEmpty()
        if (savedUrl.startsWith("http") &&
            (etUrl.text.toString() == "about:blank" || currentTab().url == "about:blank")
        ) {
            currentTab().url = savedUrl
            etUrl.setText(savedUrl)
            try {
                current.loadUri(savedUrl)
            } catch (_: Exception) {
            }
        }
    }

    private var canGoBack = false
    private var canGoForward = false
    private var isDarkMode = true
    private var isFullscreen = false

    private var isBarsAutoHidden = false
    private var lastTouchY = 0f
    private var lastBarToggleTime = 0L

    companion object {
        private const val HOME_URL = "https://www.google.com"
        private const val PREFS_NAME = "LiteBrowserPrefs"
        private const val KEY_BOOKMARKS = "bookmarks"
        private const val KEY_DARK_MODE = "dark_mode"
        private const val KEY_LAST_URL = "last_url"
        private const val DARK_EXT_LOCATION = "resource://android/assets/dark_mode/"
        private const val DARK_EXT_ID = "lite-dark-mode@example.com"
        private const val DARK_EXT_PORT = "lite_dark_mode"
        private const val REQUEST_STORAGE_PERMISSION = 1001

        @Volatile
        private var runtimeInstance: GeckoRuntime? = null

        @Volatile
        private var darkExtension: WebExtension? = null

        @Volatile
        private var latestDarkMode: Boolean = true

        @Volatile
        private var activePortOwner: java.lang.ref.WeakReference<MainActivity>? = null

        private fun toColorScheme(dark: Boolean): Int {
            return if (dark) {
                GeckoRuntimeSettings.COLOR_SCHEME_DARK
            } else {
                GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
            }
        }

        private fun getRuntime(context: Context, darkMode: Boolean? = null): GeckoRuntime {
            val existing = runtimeInstance
            if (existing != null) {
                if (darkMode != null) {
                    latestDarkMode = darkMode
                    applyRuntimeColorScheme(existing, darkMode)
                }
                return existing
            }
            return synchronized(this) {
                runtimeInstance ?: run {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    val initialDark = darkMode ?: prefs.getBoolean(KEY_DARK_MODE, true)
                    latestDarkMode = initialDark
                    GeckoRuntime.create(
                        context.applicationContext,
                        GeckoRuntimeSettings.Builder()
                            .remoteDebuggingEnabled(false)
                            .preferredColorScheme(toColorScheme(initialDark))
                            .build()
                    ).also { runtimeInstance = it }
                }
            }
        }

        private fun applyRuntimeColorScheme(runtime: GeckoRuntime, dark: Boolean) {
            try {
                runtime.settings.preferredColorScheme = toColorScheme(dark)
            } catch (_: Exception) {
            }
        }

        private fun postEnabledToPort(port: WebExtension.Port, enabled: Boolean) {
            try {
                port.postMessage(JSONObject().put("enabled", enabled))
            } catch (_: Exception) {
            }
        }

        private fun attachMessageDelegate(ext: WebExtension) {
            val messageDelegate = object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    val owner = activePortOwner?.get()
                    if (owner != null && !owner.isFinishing && !owner.isDestroyed) {
                        owner.darkExtensionPort = port
                        postEnabledToPort(port, owner.isDarkMode)
                    } else {
                        postEnabledToPort(port, latestDarkMode)
                    }

                    port.setDelegate(object : WebExtension.PortDelegate {
                        override fun onDisconnect(disconnectedPort: WebExtension.Port) {
                            val currentOwner = activePortOwner?.get()
                            if (currentOwner != null && currentOwner.darkExtensionPort === disconnectedPort) {
                                currentOwner.darkExtensionPort = null
                            }
                        }
                    })
                }
            }

            try {
                ext.setMessageDelegate(messageDelegate, DARK_EXT_PORT)
            } catch (_: Exception) {
            }
        }

        private fun ensureDarkModeExtension(
            activity: MainActivity,
            runtime: GeckoRuntime,
            enabled: Boolean,
            onPortReady: ((WebExtension.Port) -> Unit)? = null
        ) {
            latestDarkMode = enabled
            activePortOwner = java.lang.ref.WeakReference(activity)

            val existingPort = activity.darkExtensionPort
            if (existingPort != null) {
                postEnabledToPort(existingPort, enabled)
                onPortReady?.invoke(existingPort)
                return
            }

            val cached = darkExtension
            if (cached != null) {
                attachMessageDelegate(cached)
                return
            }

            runtime.webExtensionController
                .ensureBuiltIn(DARK_EXT_LOCATION, DARK_EXT_ID)
                .accept(
                    { ext ->
                        if (ext != null) {
                            darkExtension = ext
                            attachMessageDelegate(ext)
                        }
                    },
                    { }
                )
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        isDarkMode = prefs.getBoolean(KEY_DARK_MODE, true)
        latestDarkMode = isDarkMode
        val runtime = getRuntime(this, isDarkMode)

        ensureDarkModeExtension(this, runtime, isDarkMode) { port ->
            darkExtensionPort = port
            pushDarkModeToExtension()
        }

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
        btnReload.setOnClickListener { session?.reload() }
        btnBack.setOnClickListener { if (canGoBack) session?.goBack() }
        btnForward.setOnClickListener { if (canGoForward) session?.goForward() }
        btnMenu.setOnClickListener { showPopupMenu(it) }
        downloadStatusBar.setOnClickListener { showDownloadsTabDialog() }
        btnExitFullscreen.setOnClickListener { setFullscreen(false) }

        applyTheme(reloadTab = false)

        val savedStateUrl = savedInstanceState?.getString(KEY_LAST_URL)
        val initialUrl = listOfNotNull(savedStateUrl, prefs.getString(KEY_LAST_URL, null), HOME_URL)
            .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            ?: HOME_URL
        tabs.add(BrowserTab(id = nextTabId++, url = initialUrl, title = "Trang chủ"))
        switchToTab(0)
    }

    private fun pushDarkModeToExtension() {
        latestDarkMode = isDarkMode
        val port = darkExtensionPort ?: return
        try {
            port.postMessage(JSONObject().put("enabled", isDarkMode))
        } catch (_: Exception) {
            darkExtensionPort = null
        }
    }

    private fun reloadCurrentTabForTheme() {
        val current = session ?: return
        if (tabs.isEmpty()) return
        val url = currentTab().url
        if (url.startsWith("http://") || url.startsWith("https://")) {
            uiHandler.postDelayed({
                if (!isFinishing && !isDestroyed && session === current && current.isOpen) {
                    try {
                        current.reload()
                    } catch (_: Exception) {
                    }
                }
            }, 180L)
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
        if (!url.isNullOrBlank() && url != "about:blank") {
            outState.putString(KEY_LAST_URL, url)
            prefs.edit().putString(KEY_LAST_URL, url).apply()
        }
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(surfaceRecoveryRunnable)
        val url = tabs.getOrNull(activeTabIndex)?.url
        if (!url.isNullOrBlank() && url != "about:blank") {
            prefs.edit().putString(KEY_LAST_URL, url).apply()
        }
    }

    override fun onStop() {
        super.onStop()
        pendingSurfaceRecovery = true
    }

    override fun onResume() {
        super.onResume()
        resetChromeBarsImmediate()
        val runtime = getRuntime(this, isDarkMode)
        ensureDarkModeExtension(this, runtime, isDarkMode) { port ->
            darkExtensionPort = port
            pushDarkModeToExtension()
        }
        pushDarkModeToExtension()

        val current = session
        val savedUrl = prefs.getString(KEY_LAST_URL, currentTab().url)
            ?.takeIf { it.startsWith("http") }
            ?: currentTab().url

        if (current != null) {
            try {
                if (!current.isOpen) {
                    current.open(runtime)
                }
                if (geckoView.session !== current) {
                    geckoView.setSession(current)
                }
                if (pendingSurfaceRecovery) {
                    pendingSurfaceRecovery = false
                    geckoView.post {
                        geckoView.invalidate()
                        if (savedUrl.startsWith("http") && etUrl.text.toString() == "about:blank") {
                            etUrl.setText(savedUrl)
                        }
                    }
                    uiHandler.removeCallbacks(surfaceRecoveryRunnable)
                    uiHandler.postDelayed(surfaceRecoveryRunnable, 1500L)
                }
            } catch (_: Exception) {
                switchToTab(activeTabIndex)
            }
        }

        ViewCompat.requestApplyInsets(rootLayout)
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

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        if (enabled) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        }

        ViewCompat.requestApplyInsets(rootLayout)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isFullscreen) {
            setFullscreen(true)
        }
    }

    private fun currentTab(): BrowserTab = tabs[activeTabIndex]

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        val tab = currentTab()

        resetChromeBarsImmediate()
        etUrl.setText(tab.url)
        canGoBack = false
        canGoForward = false

        closeCurrentSession()
        val newSession = createGeckoSession(tab.isDesktopMode)
        session = newSession
        newSession.open(getRuntime(this, isDarkMode))
        geckoView.setSession(newSession)
        newSession.loadUri(tab.url)
        updateTabButtonBadge()
    }

    private fun createNewTab(url: String = HOME_URL) {
        tabs.add(BrowserTab(id = nextTabId++, url = url, title = "Tab mới"))
        switchToTab(tabs.lastIndex)
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        tabs.removeAt(index)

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
        val labels = tabs.mapIndexed { idx, tab ->
            val prefix = if (idx == activeTabIndex) "[Đang mở] " else ""
            val shortTitle = tab.title.take(36)
            "$prefix${idx + 1}. $shortTitle\n${tab.url}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Tabs (${tabs.size})")
            .setItems(labels) { _, which -> switchToTab(which) }
            .setPositiveButton("Tab mới") { _, _ -> createNewTab(HOME_URL) }
            .setNeutralButton("Xóa tab này") { _, _ -> closeTab(activeTabIndex) }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun closeCurrentSession() {
        try {
            geckoView.releaseSession()
        } catch (_: Exception) {
        }
        session?.let {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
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

                val contentLength = conn.contentLengthLong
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

        val cardBg = if (isDarkMode) Color.parseColor("#25272A") else Color.parseColor("#F1F3F4")
        val titleColor = if (isDarkMode) Color.parseColor("#FFFFFF") else Color.parseColor("#202124")
        val subColor = if (isDarkMode) Color.parseColor("#BDC1C6") else Color.parseColor("#5F6368")
        val accentColor = if (isDarkMode) Color.parseColor("#8AB4F8") else Color.parseColor("#1A73E8")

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
                    val tab = currentTab()
                    tab.url = url
                    if (!etUrl.hasFocus()) {
                        etUrl.setText(url)
                    }
                    prefs.edit().putString(KEY_LAST_URL, url).apply()
                }

                override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                    this@MainActivity.canGoBack = canGoBack
                }

                override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                    this@MainActivity.canGoForward = canGoForward
                }

                override fun onLoadRequest(
                    session: GeckoSession,
                    request: GeckoSession.NavigationDelegate.LoadRequest
                ): GeckoResult<AllowOrDeny>? {
                    val uri = request.uri
                    if (uri.startsWith("http://") || uri.startsWith("https://")) {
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
                    currentTab().url = url
                    if (!etUrl.hasFocus()) {
                        etUrl.setText(url)
                    }
                    progressBar.progress = 0
                    progressBar.visibility = View.VISIBLE
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    progressBar.visibility = View.GONE
                }

                override fun onProgressChange(session: GeckoSession, progress: Int) {
                    progressBar.progress = progress
                    if (progress >= 100) {
                        progressBar.visibility = View.GONE
                    }
                }
            }

            contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    currentTab().title = title?.takeIf { it.isNotBlank() } ?: "Tab mới"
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
            input.startsWith("http://") || input.startsWith("https://") -> input
            input.contains(".") && !input.contains(" ") -> "https://$input"
            else -> {
                val query = try {
                    URLEncoder.encode(input, "UTF-8")
                } catch (_: UnsupportedEncodingException) {
                    input
                }
                "https://www.google.com/search?q=$query"
            }
        }
        currentTab().url = target
        session?.loadUri(target)
    }

    private fun translateCurrentPage() {
        val url = currentTab().url
        if (url.isEmpty()) return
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

    private fun saveBookmark() {
        val url = currentTab().url
        if (url.isEmpty()) return
        val bookmarks = prefs.getStringSet(KEY_BOOKMARKS, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (bookmarks.add(url)) {
            prefs.edit().putStringSet(KEY_BOOKMARKS, bookmarks).apply()
            Toast.makeText(this, "Đã lưu vào Dấu trang!", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Trang này đã có trong Dấu trang.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showBookmarksDialog() {
        val bookmarks = prefs.getStringSet(KEY_BOOKMARKS, emptySet()).orEmpty()
        if (bookmarks.isEmpty()) {
            Toast.makeText(this, "Chưa có dấu trang nào!", Toast.LENGTH_SHORT).show()
            return
        }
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

    private fun openReaderMode() {
        val tab = currentTab()
        var fontSize = 16f
        val scrollView = ScrollView(this)
        val textView = TextView(this).apply {
            text = "URL: ${tab.url}\n\nGeckoView không hỗ trợ gọi evaluateJavascript trực tiếp như WebView."
            textSize = fontSize
            setPadding(36, 36, 36, 36)
            setLineSpacing(6f, 1.3f)
            setBackgroundColor(if (isDarkMode) Color.parseColor("#121212") else Color.parseColor("#FAF6E9"))
            setTextColor(if (isDarkMode) Color.parseColor("#E8EAED") else Color.parseColor("#2B2B2B"))
        }
        scrollView.addView(textView)

        val dialog = AlertDialog.Builder(this)
            .setTitle(tab.title)
            .setView(scrollView)
            .setPositiveButton("A+", null)
            .setNegativeButton("Đóng", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                fontSize += 2f
                textView.textSize = fontSize
            }
        }
        dialog.show()
    }

    private fun openDownloads() {
        showDownloadsTabDialog()
    }

    private fun applyTheme(reloadTab: Boolean = true) {
        latestDarkMode = isDarkMode
        val runtime = getRuntime(this, isDarkMode)

        val iconColor = if (isDarkMode) Color.parseColor("#E8EAED") else Color.parseColor("#3C4043")
        val tintList = ColorStateList.valueOf(iconColor)

        if (isDarkMode) {
            rootLayout.setBackgroundColor(Color.parseColor("#121212"))
            geckoView.setBackgroundColor(Color.parseColor("#121212"))
            topBar.setBackgroundColor(Color.parseColor("#1F1F1F"))
            bottomBar.setBackgroundColor(Color.parseColor("#1F1F1F"))
            downloadStatusBar.setBackgroundColor(Color.parseColor("#262626"))
            tvDownloadTitle.setTextColor(Color.parseColor("#FFFFFF"))
            tvDownloadMeta.setTextColor(Color.parseColor("#BDC1C6"))
            etUrl.setBackgroundResource(R.drawable.bg_url_bar_dark)
            etUrl.setTextColor(Color.parseColor("#FFFFFF"))
            etUrl.setHintTextColor(Color.parseColor("#9AA0A6"))
        } else {
            rootLayout.setBackgroundColor(Color.parseColor("#FFFFFF"))
            geckoView.setBackgroundColor(Color.parseColor("#FFFFFF"))
            topBar.setBackgroundColor(Color.parseColor("#F1F3F4"))
            bottomBar.setBackgroundColor(Color.parseColor("#F8F9FA"))
            downloadStatusBar.setBackgroundColor(Color.parseColor("#E8EAED"))
            tvDownloadTitle.setTextColor(Color.parseColor("#202124"))
            tvDownloadMeta.setTextColor(Color.parseColor("#5F6368"))
            etUrl.setBackgroundResource(R.drawable.bg_url_bar_light)
            etUrl.setTextColor(Color.parseColor("#202124"))
            etUrl.setHintTextColor(Color.parseColor("#5F6368"))
        }

        themedIcons.forEach { btn ->
            ImageViewCompat.setImageTintList(btn, tintList)
        }
        updateTabButtonBadge()

        ensureDarkModeExtension(this, runtime, isDarkMode) { port ->
            darkExtensionPort = port
            pushDarkModeToExtension()
        }

        if (reloadTab) {
            reloadCurrentTabForTheme()
        }
    }

    private fun showPopupMenu(view: View) {
        val tab = currentTab()
        val popup = PopupMenu(this, view)
        popup.menu.apply {
            add(0, 1, 0, "Tab mới")
            add(0, 2, 1, "Đóng tab hiện tại")
            add(0, 3, 2, "Tải tệp hiện tại")
            add(0, 4, 3, "Tab tải về (${downloads.size})")
            add(0, 5, 4, "Lưu dấu trang")
            add(0, 6, 5, "Xem dấu trang")
            add(0, 7, 6, "Dịch trang web")
            add(0, 8, 7, if (tab.isDesktopMode) "Chế độ di động" else "Chế độ máy tính")
            add(0, 9, 8, if (isDarkMode) "Chế độ sáng" else "Chế độ tối")
            add(0, 10, 9, "Chế độ đọc sách")
            add(0, 11, 10, if (isFullscreen) "Thoát toàn màn hình" else "Toàn màn hình")
            add(0, 12, 11, "Tải lại trang chủ")
        }

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { createNewTab(HOME_URL); true }
                2 -> { closeTab(activeTabIndex); true }
                3 -> { enqueueDownload(tab.url); true }
                4 -> { showDownloadsTabDialog(); true }
                5 -> { saveBookmark(); true }
                6 -> { showBookmarksDialog(); true }
                7 -> { translateCurrentPage(); true }
                8 -> {
                    tab.isDesktopMode = !tab.isDesktopMode
                    switchToTab(activeTabIndex)
                    true
                }
                9 -> {
                    isDarkMode = !isDarkMode
                    prefs.edit().putBoolean(KEY_DARK_MODE, isDarkMode).apply()
                    applyTheme(reloadTab = true)
                    true
                }
                10 -> { openReaderMode(); true }
                11 -> { setFullscreen(!isFullscreen); true }
                12 -> {
                    tab.url = HOME_URL
                    session?.loadUri(HOME_URL)
                    true
                }
                else -> false
            }
        }
        popup.show()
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
        uiHandler.removeCallbacks(surfaceRecoveryRunnable)
        stopDownloadPolling()
        downloads.values.forEach { it.pauseFlag.set(true) }
        downloadExecutor.shutdownNow()
        closeCurrentSession()
        if (activePortOwner?.get() === this) {
            activePortOwner = null
        }
        darkExtensionPort = null
        super.onDestroy()
    }
}
