package com.example.litebrowser

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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

class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var geckoView: org.mozilla.geckoview.GeckoView
    private lateinit var etUrl: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var prefs: SharedPreferences

    private lateinit var themedIcons: List<ImageButton>
    private lateinit var session: GeckoSession

    private var currentUrl: String = HOME_URL
    private var currentTitle: String = "Lite Browser"
    private var canGoBack = false
    private var canGoForward = false
    private var isDesktopMode = false
    private var isDarkMode = true

    companion object {
        private const val HOME_URL = "https://www.google.com"
        private const val PREFS_NAME = "LiteBrowserPrefs"
        private const val KEY_BOOKMARKS = "bookmarks"
        private const val KEY_DARK_MODE = "dark_mode"
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        @Volatile
        private var runtimeInstance: GeckoRuntime? = null

        private fun getRuntime(context: Context): GeckoRuntime {
            return runtimeInstance ?: synchronized(this) {
                runtimeInstance ?: GeckoRuntime.create(
                    context.applicationContext,
                    GeckoRuntimeSettings.Builder()
                        .remoteDebugging(false)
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
        geckoView = findViewById(R.id.geckoView)
        etUrl = findViewById(R.id.etUrl)
        progressBar = findViewById(R.id.progressBar)

        val btnHome = findViewById<ImageButton>(R.id.btnHome)
        val btnReload = findViewById<ImageButton>(R.id.btnReload)
        val btnBack = findViewById<ImageButton>(R.id.btnBack)
        val btnForward = findViewById<ImageButton>(R.id.btnForward)
        val btnBookmark = findViewById<ImageButton>(R.id.btnBookmark)
        val btnReader = findViewById<ImageButton>(R.id.btnReader)
        val btnDownloads = findViewById<ImageButton>(R.id.btnDownloads)
        val btnMenu = findViewById<ImageButton>(R.id.btnMenu)

        themedIcons = listOf(
            btnHome, btnReload, btnBack, btnForward,
            btnBookmark, btnReader, btnDownloads, btnMenu
        )

        setupGeckoSession()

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

        btnHome.setOnClickListener { session.loadUri(HOME_URL) }
        btnReload.setOnClickListener { session.reload() }
        btnBack.setOnClickListener { if (canGoBack) session.goBack() }
        btnForward.setOnClickListener { if (canGoForward) session.goForward() }
        btnBookmark.setOnClickListener { saveBookmark() }
        btnReader.setOnClickListener { openReaderMode() }
        btnDownloads.setOnClickListener { openDownloads() }
        btnMenu.setOnClickListener { showPopupMenu(it) }

        applyTheme()
        session.loadUri(HOME_URL)
    }

    private fun setupGeckoSession() {
        val settings = GeckoSessionSettings.Builder()
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .build()

        session = GeckoSession(settings)

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                url?.let {
                    currentUrl = it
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
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                currentUrl = url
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

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                currentTitle = title?.takeIf { it.isNotBlank() } ?: "Chế độ đọc sách"
            }

            override fun onExternalResponse(
                session: GeckoSession,
                response: org.mozilla.geckoview.WebResponse
            ) {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(response.uri))
                    startActivity(intent)
                    Toast.makeText(
                        this@MainActivity,
                        "Đang mở tệp tải về...",
                        Toast.LENGTH_SHORT
                    ).show()
                } catch (_: Exception) {
                    Toast.makeText(
                        this@MainActivity,
                        "Không hỗ trợ tải trực tiếp tệp này.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        // Bắt lỗi tải trang để tránh đứng màn hình
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                url?.let {
                    currentUrl = it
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

        val runtime = getRuntime(this)
        session.open(runtime)
        geckoView.setSession(session)
    }

    private fun loadUrlOrSearch(input: String) {
        if (input.isEmpty()) return
        when {
            input.startsWith("http://") || input.startsWith("https://") -> session.loadUri(input)
            input.contains(".") && !input.contains(" ") -> session.loadUri("https://$input")
            else -> {
                val query = try {
                    URLEncoder.encode(input, "UTF-8")
                } catch (_: UnsupportedEncodingException) {
                    input
                }
                session.loadUri("https://www.google.com/search?q=$query")
            }
        }
    }

    private fun translateCurrentPage() {
        if (currentUrl.isEmpty()) return
        if (currentUrl.contains("translate.google.com")) {
            Toast.makeText(this, "Trang này đang được dịch rồi!", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val encodedUrl = URLEncoder.encode(currentUrl, "UTF-8")
            val translateUrl = "https://translate.google.com/translate?sl=auto&tl=vi&u=$encodedUrl"
            session.loadUri(translateUrl)
            Toast.makeText(this, "Đang dịch sang Tiếng Việt...", Toast.LENGTH_SHORT).show()
        } catch (_: UnsupportedEncodingException) {
            Toast.makeText(this, "Lỗi mã hóa URL!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveBookmark() {
        if (currentUrl.isEmpty()) return
        val bookmarks = prefs.getStringSet(KEY_BOOKMARKS, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (bookmarks.add(currentUrl)) {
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
            .setItems(items) { _, which -> session.loadUri(items[which]) }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun openReaderMode() {
        // GeckoView không dùng evaluateJavascript kiểu WebView; mở bản xem tối giản qua Reader View / liên kết hiện tại
        var fontSize = 16f
        val scrollView = ScrollView(this)
        val textView = TextView(this).apply {
            text = "URL: $currentUrl\n\nGeckoView không hỗ trợ gọi evaluateJavascript trực tiếp như WebView. Bạn có thể mở liên kết này ở chế độ đọc ngoài hoặc quay lại trang chính."
            textSize = fontSize
            setPadding(36, 36, 36, 36)
            setLineSpacing(6f, 1.3f)
            setBackgroundColor(if (isDarkMode) Color.parseColor("#121212") else Color.parseColor("#FAF6E9"))
            setTextColor(if (isDarkMode) Color.parseColor("#E8EAED") else Color.parseColor("#2B2B2B"))
        }
        scrollView.addView(textView)

        AlertDialog.Builder(this)
            .setTitle(currentTitle)
            .setView(scrollView)
            .setPositiveButton("A+") { _, _ ->
                fontSize += 2f
                textView.textSize = fontSize
            }
            .setNegativeButton("Đóng", null)
            .show()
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
            etUrl.setBackgroundResource(R.drawable.bg_url_bar_dark)
            etUrl.setTextColor(Color.parseColor("#FFFFFF"))
            etUrl.setHintTextColor(Color.parseColor("#9AA0A6"))
        } else {
            rootLayout.setBackgroundColor(Color.parseColor("#FFFFFF"))
            topBar.setBackgroundColor(Color.parseColor("#F1F3F4"))
            bottomBar.setBackgroundColor(Color.parseColor("#F8F9FA"))
            etUrl.setBackgroundResource(R.drawable.bg_url_bar_light)
            etUrl.setTextColor(Color.parseColor("#202124"))
            etUrl.setHintTextColor(Color.parseColor("#5F6368"))
        }

        themedIcons.forEach { btn ->
            ImageViewCompat.setImageTintList(btn, tintList)
        }
    }

    private fun showPopupMenu(view: View) {
        val popup = PopupMenu(this, view)
        popup.menu.apply {
            add(0, 1, 0, "Xem dấu trang")
            add(0, 2, 1, "Dịch trang web")
            add(0, 3, 2, if (isDesktopMode) "Chế độ di động" else "Chế độ máy tính")
            add(0, 4, 3, if (isDarkMode) "Chế độ sáng" else "Chế độ tối")
            add(0, 5, 4, "Chế độ đọc sách")
            add(0, 6, 5, "Tệp đã tải về")
            add(0, 7, 6, "Xóa dữ liệu phiên (Reload)")
        }

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { showBookmarksDialog(); true }
                2 -> { translateCurrentPage(); true }
                3 -> {
                    isDesktopMode = !isDesktopMode
                    session.settings.userAgentMode =
                        if (isDesktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                        else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                    session.reload()
                    true
                }
                4 -> {
                    isDarkMode = !isDarkMode
                    prefs.edit().putBoolean(KEY_DARK_MODE, isDarkMode).apply()
                    applyTheme()
                    true
                }
                5 -> { openReaderMode(); true }
                6 -> { openDownloads(); true }
                7 -> {
                    session.stop()
                    session.loadUri(HOME_URL)
                    Toast.makeText(this, "Đã tải lại phiên mới!", Toast.LENGTH_SHORT).show()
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
            session.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::session.isInitialized) {
            session.close()
        }
        super.onDestroy()
    }
}
