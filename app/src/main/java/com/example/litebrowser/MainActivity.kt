package com.example.litebrowser

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import org.json.JSONTokener
import java.io.UnsupportedEncodingException
import java.net.URLEncoder

class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var webView: WebView
    private lateinit var etUrl: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var prefs: SharedPreferences

    private lateinit var themedIcons: List<ImageButton>

    private var isDesktopMode = false
    private var isDarkMode = true
    private lateinit var defaultUserAgent: String

    companion object {
        private const val HOME_URL = "https://www.google.com"
        private const val PREFS_NAME = "LiteBrowserPrefs"
        private const val KEY_BOOKMARKS = "bookmarks"
        private const val KEY_DARK_MODE = "dark_mode"
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        isDarkMode = prefs.getBoolean(KEY_DARK_MODE, true)

        rootLayout = findViewById(R.id.rootLayout)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        webView = findViewById(R.id.webView)
        etUrl = findViewById(R.id.etUrl)
        progressBar = findViewById(R.id.progressBar)

        val btnHome = findViewById<ImageButton>(R.id.btnHome)
        val btnReload = findViewById<ImageButton>(R.id.btnReload)
        val btnTranslate = findViewById<LinearLayout>(R.id.btnTranslate)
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

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            defaultUserAgent = userAgentString
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                etUrl.setText(url)
                progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                progressBar.visibility = View.GONE
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val errorHtml = "<html><body style='font-family:sans-serif;text-align:center;padding:40px;'>" +
                        "<h3>Không thể tải trang web</h3>" +
                        "<p style='color:#666;'>Vui lòng kiểm tra kết nối mạng và thử lại.</p>" +
                        "</body></html>"
                    view?.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                if (newProgress == 100) {
                    progressBar.visibility = View.GONE
                }
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            try {
                val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
                val request = DownloadManager.Request(Uri.parse(url)).apply {
                    setMimeType(mimetype)
                    val cookies = CookieManager.getInstance().getCookie(url)
                    addRequestHeader("cookie", cookies)
                    addRequestHeader("User-Agent", userAgent)
                    setTitle(fileName)
                    setDescription("Đang tải xuống bằng Lite Browser...")
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                }
                val dm = getSystemService(DOWNLOAD_SERVICE) as? DownloadManager
                dm?.enqueue(request)
                Toast.makeText(applicationContext, "Đang tải về: $fileName", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(applicationContext, "Lỗi tải xuống: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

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

        btnHome.setOnClickListener { webView.loadUrl(HOME_URL) }
        btnReload.setOnClickListener { webView.reload() }
        btnBack.setOnClickListener { if (webView.canGoBack()) webView.goBack() }
        btnForward.setOnClickListener { if (webView.canGoForward()) webView.goForward() }
        btnTranslate.setOnClickListener { translateCurrentPage() }
        btnBookmark.setOnClickListener { saveBookmark() }
        btnReader.setOnClickListener { openReaderMode() }
        btnDownloads.setOnClickListener {
            startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        }
        btnMenu.setOnClickListener { showPopupMenu(it) }

        applyTheme()
        webView.loadUrl(HOME_URL)
    }

    private fun loadUrlOrSearch(input: String) {
        if (input.isEmpty()) return
        when {
            input.startsWith("http://") || input.startsWith("https://") -> webView.loadUrl(input)
            input.contains(".") && !input.contains(" ") -> webView.loadUrl("https://$input")
            else -> {
                val query = try {
                    URLEncoder.encode(input, "UTF-8")
                } catch (_: UnsupportedEncodingException) {
                    input
                }
                webView.loadUrl("https://www.google.com/search?q=$query")
            }
        }
    }

    private fun translateCurrentPage() {
        val currentUrl = webView.url ?: return
        if (currentUrl.isEmpty()) return

        if (currentUrl.contains("translate.google.com")) {
            Toast.makeText(this, "Trang này đang được dịch rồi!", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val encodedUrl = URLEncoder.encode(currentUrl, "UTF-8")
            val translateUrl = "https://translate.google.com/translate?sl=auto&tl=vi&u=$encodedUrl"
            webView.loadUrl(translateUrl)
            Toast.makeText(this, "Đang dịch sang Tiếng Việt...", Toast.LENGTH_SHORT).show()
        } catch (_: UnsupportedEncodingException) {
            Toast.makeText(this, "Lỗi mã hóa URL!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveBookmark() {
        val currentUrl = webView.url ?: return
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
            .setItems(items) { _, which -> webView.loadUrl(items[which]) }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun openReaderMode() {
        val js = "(function(){ var el = document.querySelector('article') || document.body; return el ? el.innerText : ''; })();"
        webView.evaluateJavascript(js) { rawResult ->
            val cleanText = try {
                JSONTokener(rawResult).nextValue()?.toString().orEmpty()
            } catch (_: Exception) {
                rawResult.orEmpty()
            }.trim()

            if (cleanText.isEmpty()) {
                Toast.makeText(this, "Không tìm thấy nội dung để đọc!", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }

            var fontSize = 16f
            val scrollView = ScrollView(this)
            val textView = TextView(this).apply {
                text = cleanText
                textSize = fontSize
                setPadding(36, 36, 36, 36)
                setLineSpacing(6f, 1.3f)
                setBackgroundColor(if (isDarkMode) Color.parseColor("#121212") else Color.parseColor("#FAF6E9"))
                setTextColor(if (isDarkMode) Color.parseColor("#E8EAED") else Color.parseColor("#2B2B2B"))
            }
            scrollView.addView(textView)

            AlertDialog.Builder(this)
                .setTitle(webView.title ?: "Chế độ đọc sách")
                .setView(scrollView)
                .setPositiveButton("A+") { _, _ ->
                    fontSize += 2f
                    textView.textSize = fontSize
                }
                .setNegativeButton("Đóng", null)
                .show()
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
            add(0, 2, 1, if (isDesktopMode) "Chế độ di động" else "Chế độ máy tính")
            add(0, 3, 2, if (isDarkMode) "Chế độ sáng" else "Chế độ tối")
            add(0, 4, 3, "Chế độ đọc sách")
            add(0, 5, 4, "Tệp đã tải về")
            add(0, 6, 5, "Xóa Cache (Giải phóng RAM)")
        }

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { showBookmarksDialog(); true }
                2 -> {
                    isDesktopMode = !isDesktopMode
                    webView.settings.userAgentString =
                        if (isDesktopMode) DESKTOP_USER_AGENT else defaultUserAgent
                    webView.reload()
                    true
                }
                3 -> {
                    isDarkMode = !isDarkMode
                    prefs.edit().putBoolean(KEY_DARK_MODE, isDarkMode).apply()
                    applyTheme()
                    true
                }
                4 -> { openReaderMode(); true }
                5 -> {
                    startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
                    true
                }
                6 -> {
                    webView.clearCache(true)
                    webView.clearHistory()
                    Toast.makeText(this, "Đã dọn dẹp Cache!", Toast.LENGTH_SHORT).show()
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
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
