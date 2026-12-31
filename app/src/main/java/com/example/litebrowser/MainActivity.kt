package com.example.litebrowser

import android.Manifest
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.EditText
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
import androidx.core.widget.ImageViewCompat
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
import java.io.UnsupportedEncodingException
import java.net.URLEncoder
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private data class BrowserTab(
        val id: Long,
        var url: String = HOME_URL,
        var title: String = "Tab mới",
        var isDesktopMode: Boolean = false
    )

    private data class PendingDownload(
        val url: String,
        val mimeType: String?
    )

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var downloadStatusBar: LinearLayout
    private lateinit var tvDownloadTitle: TextView
    private lateinit var tvDownloadMeta: TextView
    private lateinit var pbDownload: ProgressBar
    private lateinit var geckoView: org.mozilla.geckoview.GeckoView
    private lateinit var etUrl: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var btnTabs: ImageButton
    private lateinit var prefs: SharedPreferences

    private lateinit var themedIcons: List<ImageButton>
    private var session: GeckoSession? = null

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = 0
    private var nextTabId = 1L

    private var pendingDownloadRequest: PendingDownload? = null

    private val activeDownloadIds = LinkedHashSet<Long>()
    private val lastBytesMap = HashMap<Long, Long>()
    private val lastTimeMap = HashMap<Long, Long>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var isPollingDownloads = false

    private val downloadPollRunnable = object : Runnable {
        override fun run() {
            updateActiveDownloadsUi()
            if (activeDownloadIds.isNotEmpty()) {
                uiHandler.postDelayed(this, 600L)
            } else {
                isPollingDownloads = false
            }
        }
    }

    private var canGoBack = false
    private var canGoForward = false
    private var isDarkMode = true

    companion object {
        private const val HOME_URL = "https://www.google.com"
        private const val PREFS_NAME = "LiteBrowserPrefs"
        private const val KEY_BOOKMARKS = "bookmarks"
        private const val KEY_DARK_MODE = "dark_mode"
        private const val REQUEST_STORAGE_PERMISSION = 1001

        @Volatile
        private var runtimeInstance: GeckoRuntime? = null

        private fun getRuntime(context: Context): GeckoRuntime {
            return runtimeInstance ?: synchronized(this) {
                runtimeInstance ?: GeckoRuntime.create(
                    context.applicationContext,
                    GeckoRuntimeSettings.Builder()
                        .remoteDebuggingEnabled(false)
                        .build()
                ).also { runtimeInstance = it }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        isDarkMode = prefs.getBoolean(KEY_DARK_MODE, true)

        rootLayout = findViewById(R.id.rootLayout)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        downloadStatusBar = findViewById(R.id.downloadStatusBar)
        tvDownloadTitle = findViewById(R.id.tvDownloadTitle)
        tvDownloadMeta = findViewById(R.id.tvDownloadMeta)
        pbDownload = findViewById(R.id.pbDownload)
        geckoView = findViewById(R.id.geckoView)
        etUrl = findViewById(R.id.etUrl)
        progressBar = findViewById(R.id.progressBar)

        btnTabs = findViewById(R.id.btnTabs)
        val btnReload = findViewById<ImageButton>(R.id.btnReload)
        val btnBack = findViewById<ImageButton>(R.id.btnBack)
        val btnForward = findViewById<ImageButton>(R.id.btnForward)
        val btnMenu = findViewById<ImageButton>(R.id.btnMenu)

        themedIcons = listOf(btnTabs, btnReload, btnBack, btnForward, btnMenu)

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
        downloadStatusBar.setOnClickListener { openDownloads() }

        applyTheme()

        tabs.add(BrowserTab(id = nextTabId++, url = HOME_URL, title = "Trang chủ"))
        switchToTab(0)
    }

    private fun currentTab(): BrowserTab = tabs[activeTabIndex]

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        val tab = currentTab()

        etUrl.setText(tab.url)
        canGoBack = false
        canGoForward = false

        closeCurrentSession()
        val newSession = createGeckoSession(tab.isDesktopMode)
        session = newSession
        newSession.open(getRuntime(this))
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
            .setItems(labels) { _, which ->
                switchToTab(which)
            }
            .setPositiveButton("Tab mới") { _, _ ->
                createNewTab(HOME_URL)
            }
            .setNeutralButton("Xóa tab này") { _, _ ->
                closeTab(activeTabIndex)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun closeCurrentSession() {
        session?.let {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        session = null
    }

    private fun enqueueDownload(url: String, mimeType: String? = null) {
        if (url.isBlank()) return

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadRequest = PendingDownload(url, mimeType)
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_STORAGE_PERMISSION
            )
            return
        }

        val cleanUrl = url.substringBefore("?").substringBefore("#")
        val ext = MimeTypeMap.getFileExtensionFromUrl(cleanUrl)?.lowercase()
        val guessedMime = mimeType ?: ext?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
        val fileName = URLUtil.guessFileName(url, null, guessedMime)

        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription(url)
                guessedMime?.let { setMimeType(it) }
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val downloadId = dm.enqueue(request)
            activeDownloadIds.add(downloadId)
            lastBytesMap[downloadId] = 0L
            lastTimeMap[downloadId] = SystemClock.elapsedRealtime()
            startDownloadPolling()
            Toast.makeText(this, "Đang tải: $fileName", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {
                Toast.makeText(this, "Không thể tải tệp này.", Toast.LENGTH_SHORT).show()
            }
        }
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

    private fun updateActiveDownloadsUi() {
        if (activeDownloadIds.isEmpty()) {
            downloadStatusBar.visibility = View.GONE
            return
        }

        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val query = DownloadManager.Query().setFilterById(*activeDownloadIds.toLongArray())
        val now = SystemClock.elapsedRealtime()

        val finishedIds = mutableListOf<Long>()
        var shownAny = false

        dm.query(query)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
            val titleIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
            val bytesIdx = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val totalIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)

            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                val title = if (titleIdx >= 0) cursor.getString(titleIdx) ?: "Tệp tải về" else "Tệp tải về"
                val downloaded = if (bytesIdx >= 0) cursor.getLong(bytesIdx) else 0L
                val total = if (totalIdx >= 0) cursor.getLong(totalIdx) else -1L
                val status = if (statusIdx >= 0) cursor.getInt(statusIdx) else DownloadManager.STATUS_RUNNING

                val prevBytes = lastBytesMap[id] ?: downloaded
                val prevTime = lastTimeMap[id] ?: now
                val dtMs = (now - prevTime).coerceAtLeast(1L)
                val speedKBs = if (dtMs >= 200L) {
                    ((downloaded - prevBytes).coerceAtLeast(0L) * 1000.0) / (dtMs * 1024.0)
                } else {
                    0.0
                }
                lastBytesMap[id] = downloaded
                lastTimeMap[id] = now

                if (status == DownloadManager.STATUS_SUCCESSFUL || status == DownloadManager.STATUS_FAILED) {
                    finishedIds.add(id)
                    continue
                }

                if (!shownAny) {
                    shownAny = true
                    downloadStatusBar.visibility = View.VISIBLE
                    val queueNote = if (activeDownloadIds.size > 1) " (+${activeDownloadIds.size - 1})" else ""
                    tvDownloadTitle.text = "$title$queueNote"

                    val speedText = String.format(Locale.US, "%.1f KB/s", speedKBs)
                    val downloadedText = formatSize(downloaded)

                    if (total > 0L) {
                        val remaining = (total - downloaded).coerceAtLeast(0L)
                        val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        pbDownload.isIndeterminate = false
                        pbDownload.progress = pct
                        tvDownloadMeta.text = "$speedText • Đã tải: $downloadedText • Còn lại: ${formatSize(remaining)} ($pct%)"
                    } else {
                        pbDownload.isIndeterminate = true
                        tvDownloadMeta.text = "$speedText • Đã tải: $downloadedText • Còn lại: --"
                    }
                }
            }
        }

        finishedIds.forEach { id ->
            activeDownloadIds.remove(id)
            lastBytesMap.remove(id)
            lastTimeMap.remove(id)
        }

        if (!shownAny && activeDownloadIds.isEmpty()) {
            downloadStatusBar.visibility = View.GONE
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_STORAGE_PERMISSION) {
            val pending = pendingDownloadRequest
            pendingDownloadRequest = null
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED && pending != null) {
                enqueueDownload(pending.url, pending.mimeType)
            } else {
                Toast.makeText(this, "Cần quyền lưu trữ để tải tệp trên Android này.", Toast.LENGTH_SHORT).show()
            }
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
                    url?.let {
                        currentTab().url = it
                        etUrl.setText(it)
                    }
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
                    currentTab().url = url
                    etUrl.setText(url)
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
        try {
            startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        } catch (_: Exception) {
            Toast.makeText(this, "ROM không có trình quản lý tải xuống mặc định.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyTheme() {
        val iconColor = if (isDarkMode) Color.parseColor("#E8EAED") else Color.parseColor("#3C4043")
        val tintList = ColorStateList.valueOf(iconColor)

        if (isDarkMode) {
            rootLayout.setBackgroundColor(Color.parseColor("#121212"))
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
    }

    private fun showPopupMenu(view: View) {
        val tab = currentTab()
        val popup = PopupMenu(this, view)
        popup.menu.apply {
            add(0, 1, 0, "Tab mới")
            add(0, 2, 1, "Đóng tab hiện tại")
            add(0, 3, 2, "Tải tệp hiện tại")
            add(0, 4, 3, "Lưu dấu trang")
            add(0, 5, 4, "Xem dấu trang")
            add(0, 6, 5, "Dịch trang web")
            add(0, 7, 6, if (tab.isDesktopMode) "Chế độ di động" else "Chế độ máy tính")
            add(0, 8, 7, if (isDarkMode) "Chế độ sáng" else "Chế độ tối")
            add(0, 9, 8, "Chế độ đọc sách")
            add(0, 10, 9, "Tệp đã tải về")
            add(0, 11, 10, "Tải lại trang chủ")
        }

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { createNewTab(HOME_URL); true }
                2 -> { closeTab(activeTabIndex); true }
                3 -> { enqueueDownload(tab.url); true }
                4 -> { saveBookmark(); true }
                5 -> { showBookmarksDialog(); true }
                6 -> { translateCurrentPage(); true }
                7 -> {
                    tab.isDesktopMode = !tab.isDesktopMode
                    switchToTab(activeTabIndex)
                    true
                }
                8 -> {
                    isDarkMode = !isDarkMode
                    prefs.edit().putBoolean(KEY_DARK_MODE, isDarkMode).apply()
                    applyTheme()
                    true
                }
                9 -> { openReaderMode(); true }
                10 -> { openDownloads(); true }
                11 -> {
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
        if (canGoBack) {
            session?.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        stopDownloadPolling()
        closeCurrentSession()
        super.onDestroy()
    }
}
