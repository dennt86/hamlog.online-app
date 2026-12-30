package online.hamlog.mobile

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.PendingIntent
import android.content.Intent
import android.content.ContentValues
import android.content.Context
import android.content.BroadcastReceiver
import android.content.pm.PackageManager
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.PermissionRequest
import android.webkit.WebResourceRequest
import android.webkit.WebView.WebViewTransport
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Button
import android.widget.Toast
import android.net.Uri
import android.provider.MediaStore
import android.os.Environment
import android.webkit.WebSettings
import android.util.Log
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONTokener
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private inline fun <T> HttpURLConnection.useConnection(block: (HttpURLConnection) -> T): T = try {
    block(this)
} finally {
    disconnect()
}

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var title: TextView
    private lateinit var tabs: List<TextView>
    private lateinit var navFrame: FrameLayout
    private lateinit var navDivider: View
    private var activeUrl = "https://hamlog.online/account/"
    private val mainHandler = Handler(Looper.getMainLooper())
    private var progressTimeout: Runnable? = null
    private var progressPageToken: String? = null
    private var progressTimedOut = false
    private var failedUrl: String? = null
    private var errorPageLoading = false
    private var pageLoadInProgress = false
    private var fileCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var geoCallback: GeolocationPermissions.Callback? = null
    private var geoOrigin: String? = null
    private var textZoomPercent = 100
    private var moreMenuScrollPosition = 0
    private lateinit var zoomOutButton: TextView
    private lateinit var zoomInButton: TextView
    private lateinit var refreshButton: TextView
    private val pendingWebAudioPermissionRequests = mutableListOf<PermissionRequest>()
    private var audioPermissionRequestInFlight = false
    private val agentKeyExecutor = Executors.newSingleThreadExecutor()
    private val downloadExecutor = Executors.newSingleThreadExecutor()
    private val updateExecutor = Executors.newSingleThreadExecutor()
    private val systemBackCallback = OnBackInvokedCallback { handleBackPressed() }

    private data class Tab(
        val label: String,
        val icon: String,
        val url: String,
        val description: String,
        val action: String? = null,
    )
    private val mainTabs = listOf(
        Tab("Новая\nQSO", "+", "", "Создать новую радиосвязь QSO", "new_qso"),
        Tab("Онлайн\nжурнал", "▤", "https://hamlog.online/account/online.php", "Открыть онлайн-журнал радиосвязей"),
        Tab("Цифровой\nжурнал", "◉", "https://hamlog.online/account/onlinedigi.php", "Открыть журнал цифровых радиосвязей DIGI"),
        Tab("QSL-\nкарточки", "▣", "https://hamlog.online/account/inbound.php", "Открыть входящие QSL-карточки и подтверждения"),
        Tab("Все\nразделы", "•••", "", "Открыть меню со всеми разделами приложения")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                systemBackCallback,
            )
        }
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        clearOldTransportData()
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        textZoomPercent = getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE)
            .getInt(TEXT_ZOOM_KEY, 100).coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
        if (Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else {
            window.statusBarColor = Color.rgb(9, 23, 39)
        }
        if (Build.VERSION.SDK_INT in 26..34) {
            window.navigationBarColor = Color.rgb(255, 255, 255)
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else if (Build.VERSION.SDK_INT < 26) {
            window.navigationBarColor = Color.rgb(9, 23, 39)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(if (Build.VERSION.SDK_INT >= 35) NAVY else WHITE)
            isFocusableInTouchMode = true
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(14), dp(10)); setBackgroundColor(NAVY)
        }
        val brand = TextView(this).apply {
            text = "⌁"; textSize = 30f; setTextColor(TEAL); gravity = Gravity.CENTER
            background = rounded(Color.rgb(21, 45, 65), 14); layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        val brandText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        val brandName = TextView(this).apply { text = "HAMLOG"; textSize = 18f; setTextColor(WHITE); setTypeface(null, Typeface.BOLD) }
        brandText.addView(brandName)
        title = TextView(this).apply { text = "Радиолюбительский журнал"; textSize = 12f; setTextColor(Color.rgb(177, 195, 211)) }
        brandText.addView(title)
        listOf(brand, brandText, brandName, title).forEach { homeTarget ->
            homeTarget.contentDescription = "Открыть главную страницу HAMLOG"
            homeTarget.isFocusable = true
            homeTarget.setOnClickListener { openHome() }
        }
        zoomOutButton = TextView(this).apply {
            text = "A−"; textSize = 14f; setTextColor(WHITE); gravity = Gravity.CENTER
            background = rounded(Color.rgb(21, 45, 65), 14)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4) }
            isFocusable = true
            setOnClickListener { adjustTextZoom(-10) }
        }
        zoomInButton = TextView(this).apply {
            text = "A+"; textSize = 14f; setTextColor(WHITE); gravity = Gravity.CENTER
            background = rounded(Color.rgb(21, 45, 65), 14)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(4) }
            isFocusable = true
            setOnClickListener { adjustTextZoom(10) }
        }
        refreshButton = TextView(this).apply {
            text = "↻"; textSize = 26f; setTextColor(WHITE); gravity = Gravity.CENTER
            background = rounded(Color.rgb(21, 45, 65), 14); layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) }
            contentDescription = "Обновить текущую страницу HAMLOG"
            if (Build.VERSION.SDK_INT >= 26) tooltipText = "Обновить страницу"
            setOnClickListener {
                if (pageLoadInProgress) {
                    Toast.makeText(this@MainActivity, "Страница ещё загружается. Повторная загрузка не нужна.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val pageLabel = web.title?.takeIf { it.isNotBlank() } ?: "страницу HAMLOG"
                Toast.makeText(this@MainActivity, "Обновляю «$pageLabel». Данные не изменяются.", Toast.LENGTH_SHORT).show()
                setPageLoadInProgress(true)
                startProgressTimeout(web.url.orEmpty())
                if (failedUrl != null) retryFailedPage() else web.reload()
            }
        }
        bar.addView(brand)
        bar.addView(brandText, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(zoomOutButton)
        bar.addView(zoomInButton)
        bar.addView(refreshButton)
        refreshZoomControls()
        root.addView(bar)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = android.content.res.ColorStateList.valueOf(TEAL)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(232, 239, 244))
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))

        web = WebView(this).apply {
            setBackgroundColor(WHITE)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            if (Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
            // Keep the CSS viewport at the phone width; overview mode was forcing desktop layouts
            // and clipping the site navigation and form columns on compact screens.
            settings.useWideViewPort = false
            settings.loadWithOverviewMode = false
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.textZoom = textZoomPercent
            settings.javaScriptCanOpenWindowsAutomatically = false
            // Keep target="_blank" / window.open navigations in this same WebView.
            // Popup WebViews can escape when HAMLOG redirects them after creation.
            settings.setSupportMultipleWindows(false)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(
                    this,
                    "HamlogNativeTheme",
                    setOf("https://hamlog.online", "https://*.hamlog.online"),
                    object : WebViewCompat.WebMessageListener {
                        override fun onPostMessage(
                            view: WebView,
                            message: WebMessageCompat,
                            sourceOrigin: Uri,
                            isMainFrame: Boolean,
                            replyProxy: JavaScriptReplyProxy,
                        ) {
                            if (!isMainFrame || !isTrustedHamlog(sourceOrigin)) return
                            val command = message.data ?: return
                            runOnUiThread {
                                if (isFinishing || isDestroyed || view !== web || !isTrustedHamlog(Uri.parse(web.url.orEmpty()))) return@runOnUiThread
                                when (command) {
                                    "theme:true", "theme:false" -> {
                                        val enabled = command == "theme:true"
                                        getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).edit()
                                            .putBoolean(DARK_THEME_KEY, enabled).apply()
                                        applyNativeTheme(enabled)
                                    }
                                    "retry" -> retryFailedPage()
                                    "home" -> this@MainActivity.openHome()
                                }
                            }
                        }
                    },
                )
            }
            setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                downloadHamlogFile(url, userAgent, contentDisposition, mimeType)
            })
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, value: Int) {
                    this@MainActivity.progress.progress = value
                    if (value >= 100) {
                        progressTimedOut = false
                        this@MainActivity.progress.visibility = View.GONE
                        cancelProgressTimeout()
                    } else {
                        this@MainActivity.progress.visibility = if (progressTimedOut) View.GONE else View.VISIBLE
                    }
                }

                override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
                    if (!isUserGesture) return false
                    val popup = WebView(this@MainActivity)
                    popup.settings.javaScriptEnabled = true
                    popup.settings.domStorageEnabled = true
                    popup.settings.allowFileAccess = false
                    popup.settings.allowContentAccess = false
                    popup.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    popup.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(popupView: WebView, request: WebResourceRequest): Boolean {
                            val uri = request.url
                            if (uri.scheme == "hamlogagent") {
                                if (request.isForMainFrame && isTrustedHamlog(Uri.parse(web.url ?: ""))) processAgentKey(uri)
                                popupView.destroy(); return true
                            }
                            if (isWebUri(uri)) loadWebUri(uri) else openSystemUri(uri)
                            popupView.destroy()
                            return true
                        }

                        @android.annotation.SuppressLint("NewApi")
                        override fun onRenderProcessGone(popupView: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                            popupView.destroy()
                            return true
                        }
                    }
                    val transport = resultMsg.obj as WebViewTransport
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onShowFileChooser(
                    view: WebView?, callback: android.webkit.ValueCallback<Array<Uri>>,
                    params: FileChooserParams
                ): Boolean {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = callback
                    return try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(params.createIntent(), FILE_PICKER_REQUEST)
                        true
                    } catch (_: Exception) {
                        fileCallback = null
                        callback.onReceiveValue(null)
                        Toast.makeText(this@MainActivity, "Не удалось открыть выбор файла", Toast.LENGTH_SHORT).show()
                        false
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                    if (!isTrustedHamlog(Uri.parse(origin))) {
                        callback.invoke(origin, false, false)
                        return
                    }
                    val fine = android.Manifest.permission.ACCESS_FINE_LOCATION
                    val coarse = android.Manifest.permission.ACCESS_COARSE_LOCATION
                    if (checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED ||
                        checkSelfPermission(coarse) == PackageManager.PERMISSION_GRANTED) {
                        callback.invoke(origin, true, false)
                    } else {
                        geoCallback?.invoke(geoOrigin ?: "", false, false)
                        geoOrigin = origin
                        geoCallback = callback
                        requestPermissions(arrayOf(fine, coarse), GEO_REQUEST)
                    }
                }

                override fun onPermissionRequest(request: PermissionRequest) {
                    val origin = request.origin
                    val trustedOrigin = origin.scheme.equals("https", ignoreCase = true) &&
                        (origin.host == "hamlog.online" || origin.host?.endsWith(".hamlog.online") == true)
                    val audioResources = request.resources.filter { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }.toTypedArray()
                    if (!trustedOrigin || audioResources.isEmpty()) {
                        request.deny()
                        return
                    }
                    if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(audioResources)
                    } else {
                        pendingWebAudioPermissionRequests.add(request)
                        if (!audioPermissionRequestInFlight) {
                            audioPermissionRequestInFlight = true
                            val microphonePermission = android.Manifest.permission.RECORD_AUDIO
                            val permissionPrefs = getSharedPreferences(AUDIO_PERMISSION_PREFS, MODE_PRIVATE)
                            if (permissionPrefs.getBoolean(AUDIO_PERMISSION_REQUESTED, false) &&
                                !shouldShowRequestPermissionRationale(microphonePermission)) {
                                showAudioPermissionSettingsDialog()
                            } else {
                                permissionPrefs.edit().putBoolean(AUDIO_PERMISSION_REQUESTED, true).apply()
                                requestPermissions(arrayOf(microphonePermission), AUDIO_REQUEST)
                            }
                        }
                    }
                }

                override fun onPermissionRequestCanceled(request: PermissionRequest) {
                    pendingWebAudioPermissionRequests.remove(request)
                }
            }
            webViewClient = object : WebViewClient() {
                @Suppress("DEPRECATION")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                    handleWebNavigation(view, Uri.parse(url), true)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    return handleWebNavigation(view, request.url, request.isForMainFrame)
                }

                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    if (errorPageLoading) return
                    failedUrl = null
                    activeUrl = url
                    view.visibility = View.INVISIBLE
                    setPageLoadInProgress(true)
                    startProgressTimeout(url)
                    updateTitle()
                }

                override fun onPageCommitVisible(view: WebView, url: String) {
                    if (errorPageLoading) return
                    injectMobileEnhancements(view, url)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (errorPageLoading) {
                        // The failed request itself also "finishes" just before the error page does.
                        if (view.title == ERROR_PAGE_TITLE || url != failedUrl) errorPageLoading = false
                        view.visibility = View.VISIBLE
                        return
                    }
                    if (url != view.url && view.progress < 100) return
                    injectMobileEnhancements(view, url)
                    // Never leave a finished page hidden: external sites get no layout script to reveal them.
                    view.visibility = View.VISIBLE
                    cancelProgressTimeout()
                    setPageLoadInProgress(false)
                    view.clearFocus()
                    view.postDelayed({
                        if (!isFinishing && !isDestroyed) {
                            view.clearFocus()
                            (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                                ?.hideSoftInputFromWindow(view.windowToken, 0)
                        }
                    }, 250)
                    CookieManager.getInstance().flush()
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: android.webkit.WebResourceError,
                ) {
                    if (request.isForMainFrame) {
                        Log.w("HamlogWeb", "Page request failed (${error.errorCode}) at ${request.url.host}: ${error.description}")
                        showNetworkError(view, request.url.toString())
                    }
                }

                override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                    handler.cancel()
                    Log.w("HamlogWeb", "TLS certificate rejected at ${Uri.parse(error.url).host}")
                    if (error.url == activeUrl) showNetworkError(view, error.url)
                }

                @android.annotation.SuppressLint("NewApi")
                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    if (view !== web || isFinishing || isDestroyed) return true
                    Log.e("HamlogWeb", "WebView renderer exited (crashed=${detail.didCrash()})")
                    val resumeUrl = view.url?.takeIf { isTrustedHamlog(Uri.parse(it)) }
                        ?: activeUrl.takeIf { isTrustedHamlog(Uri.parse(it)) }
                        ?: "https://hamlog.online/account/"
                    getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).edit().putString(RESUME_URL_KEY, resumeUrl).apply()
                    finish()
                    startActivity(Intent(this@MainActivity, MainActivity::class.java).apply {
                        putExtra(EXTRA_RESUME_URL, resumeUrl)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    })
                    return true
                }
            }
        }
        val webContainer = FrameLayout(this)
        webContainer.addView(web, FrameLayout.LayoutParams(-1, -1))
        root.addView(webContainer, LinearLayout.LayoutParams(-1, 0, 1f))

        navFrame = FrameLayout(this).apply { setBackgroundColor(WHITE) }
        navDivider = View(this).apply { setBackgroundColor(Color.rgb(229, 235, 241)) }
        navFrame.addView(navDivider, FrameLayout.LayoutParams(-1, dp(1), Gravity.TOP))
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(4), dp(3), dp(4), dp(3)) }
        tabs = mainTabs.mapIndexed { index, tab ->
            val item = TextView(this).apply {
                text = "${tab.icon}\n${tab.label}"; textSize = 10f; gravity = Gravity.CENTER
                contentDescription = tab.description
                setPadding(dp(1), dp(2), dp(1), dp(2))
                isSingleLine = false
                setOnClickListener {
                    when {
                        tab.action == "new_qso" -> startQsoEntry()
                        tab.url.isNotEmpty() -> openTab(index)
                        else -> showMore()
                    }
                }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, dp(60), 1f))
            item
        }
        navFrame.addView(nav, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(navFrame)
        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
                val bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                // Edge-to-edge windows are no longer resized by adjustResize, so the keyboard is our job too.
                val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
                val keyboardVisible = insets.isVisible(WindowInsets.Type.ime()) && keyboard > 0
                view.setPadding(safe.left, safe.top, safe.right, if (keyboardVisible) keyboard else 0)
                navFrame.visibility = if (keyboardVisible) View.GONE else View.VISIBLE
                navFrame.setPadding(0, 0, 0, bottom)
                // Consumed: newer WebView versions would otherwise subtract the keyboard a second time.
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 35) root.requestApplyInsets()
        root.requestFocus()

        val recoveryUrl = intent?.getStringExtra(EXTRA_RESUME_URL)
        if (!recoveryUrl.isNullOrBlank() && isTrustedHamlog(Uri.parse(recoveryUrl))) {
            activeUrl = recoveryUrl
            getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).edit().remove(RESUME_URL_KEY).apply()
        } else if (savedInstanceState != null) {
            activeUrl = savedInstanceState.getString("activeUrl") ?: activeUrl
        } else if (intent?.action == ACTION_AGENT_AUTH) {
            activeUrl = AGENT_AUTH_URL
        }
        refreshTabs()
        applyNativeTheme(getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).getBoolean(DARK_THEME_KEY, false))
        val restored = if (!recoveryUrl.isNullOrBlank()) null else savedInstanceState?.let { web.restoreState(it) }
        if (restored == null) web.loadUrl(activeUrl)
        // A recreated activity keeps its old intent; the key link in it has been handled already.
        if (savedInstanceState == null) handleAgentIntent(intent)
    }

    private fun openTab(index: Int) {
        val tab = mainTabs[index]
        val currentPage = runCatching {
            Uri.parse(web.url.orEmpty()).let { "${it.scheme}://${it.host}${it.path.orEmpty()}".trimEnd('/') }
        }.getOrDefault("")
        val targetPage = runCatching {
            Uri.parse(tab.url).let { "${it.scheme}://${it.host}${it.path.orEmpty()}".trimEnd('/') }
        }.getOrDefault(tab.url)
        if (currentPage != targetPage) {
            activeUrl = tab.url
            web.loadUrl(tab.url)
        }
        updateTitle(); refreshTabs()
    }

    private fun downloadHamlogFile(url: String, userAgent: String, contentDisposition: String?, mimeType: String?) {
        val uri = Uri.parse(url)
        if (!isTrustedHamlog(uri)) {
            Toast.makeText(this, "Скачивание разрешено только с HAMLOG.online", Toast.LENGTH_LONG).show()
            return
        }
        val filename = DownloadNames.choose(contentDisposition, uri.lastPathSegment)
        val cookie = CookieManager.getInstance().getCookie(url)
        downloadExecutor.execute {
            var destination: Uri? = null
            var pendingFile: java.io.File? = null
            try {
                val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", userAgent)
                    if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
                }
                connection.useConnection { http ->
                    if (http.responseCode !in 200..299) throw IllegalStateException("Download request failed")
                    val declaredLength = http.contentLengthLong
                    if (declaredLength > MAX_DOWNLOAD_BYTES) throw IllegalStateException("Download is too large")
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                        put(MediaStore.MediaColumns.MIME_TYPE, mimeType ?: "application/octet-stream")
                        if (Build.VERSION.SDK_INT >= 29) {
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/HAMLOG")
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                    }
                    val output: java.io.OutputStream
                    if (Build.VERSION.SDK_INT >= 29) {
                        destination = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: throw IllegalStateException("Unable to create download")
                        output = contentResolver.openOutputStream(destination!!)
                            ?: throw IllegalStateException("Unable to open download")
                    } else {
                        val dir = java.io.File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir, "HAMLOG")
                        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Unable to create download folder")
                        pendingFile = java.io.File(dir, filename)
                        output = pendingFile!!.outputStream()
                    }
                    output.use { out ->
                        http.inputStream.use { input ->
                            val buffer = ByteArray(16 * 1024)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > MAX_DOWNLOAD_BYTES) throw IllegalStateException("Download is too large")
                                out.write(buffer, 0, count)
                            }
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 29) {
                        contentResolver.update(destination!!, ContentValues().apply {
                            put(MediaStore.MediaColumns.IS_PENDING, 0)
                        }, null, null)
                    }
                }
                val savedMessage = if (Build.VERSION.SDK_INT >= 29) "Файл сохранён в Загрузки/HAMLOG" else "Файл сохранён в папке приложения HAMLOG"
                runOnUiThread { Toast.makeText(this, savedMessage, Toast.LENGTH_LONG).show() }
            } catch (_: Exception) {
                destination?.let { runCatching { contentResolver.delete(it, null, null) } }
                pendingFile?.delete()
                runOnUiThread { Toast.makeText(this, "Не удалось скачать файл. Проверьте подключение и повторите попытку.", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun retryFailedPage() {
        errorPageLoading = false
        web.loadUrl(failedUrl ?: activeUrl)
    }

    private fun showNetworkError(view: WebView, url: String) {
        cancelProgressTimeout()
        setPageLoadInProgress(false)
        progress.visibility = View.GONE
        view.visibility = View.VISIBLE
        failedUrl = url
        activeUrl = url
        errorPageLoading = true
        val dark = getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).getBoolean(DARK_THEME_KEY, false)
        val background = if (dark) "#101b22" else "#f4f8fa"
        val foreground = if (dark) "#edf4f7" else "#091727"
        val secondary = if (dark) "#b0c3cc" else "#667789"
        val button = if (dark) "#67c8bc" else "#1675a8"
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <meta charset="utf-8"><title>$ERROR_PAGE_TITLE</title><style>
            *{box-sizing:border-box}body{margin:0;background:$background;color:$foreground;font:16px sans-serif}
            main{min-height:100vh;display:flex;align-items:center;justify-content:center;padding:28px}
            section{max-width:420px;text-align:center} .icon{font-size:44px;margin-bottom:18px}
            h1{font-size:22px;margin:0 0 12px}p{color:$secondary;line-height:1.55;margin:0 0 24px}
            button{border:0;border-radius:14px;padding:14px 24px;background:$button;color:white;font-size:16px;font-weight:600}
            </style></head><body><main><section><div class="icon">⌁</div>
            <h1>Не удалось открыть страницу</h1>
            <p>Не удалось загрузить страницу HAMLOG. Проверьте подключение, повторите попытку или вернитесь на главную.</p>
            <button onclick="HamlogNativeTheme.postMessage('retry')">Повторить</button>
            <button style="margin-left:8px" onclick="HamlogNativeTheme.postMessage('home')">На главную</button>
            </section></main></body></html>
        """.trimIndent()
        // The buttons work only while the page counts as HAMLOG: without a history URL
        // WebView reports "about:blank" and the native bridge rejects their messages.
        val pageUrl = url.takeIf { isTrustedHamlog(Uri.parse(it)) } ?: "https://hamlog.online/"
        view.loadDataWithBaseURL(pageUrl, html, "text/html", "UTF-8", pageUrl)
    }

    private fun refreshTabs() {
        if (!::tabs.isInitialized) return
        val dark = getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).getBoolean(DARK_THEME_KEY, false)
        val activePath = Uri.parse(activeUrl).path.orEmpty().trimEnd('/').lowercase()
        tabs.forEachIndexed { i, view ->
            val selected = when (i) {
                1 -> activePath == "/account/online.php"
                2 -> activePath == "/account/onlinedigi.php"
                3 -> activePath == "/account/inbound.php"
                else -> false
            }
            view.isSelected = selected
            view.setTextColor(if (selected) (if (dark) Color.rgb(109, 213, 231) else BLUE) else (if (dark) Color.rgb(173, 192, 202) else MUTED))
            view.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            view.background = if (selected) rounded(if (dark) Color.rgb(31, 59, 69) else Color.rgb(232, 244, 250), 16) else null
        }
    }

    private fun applyNativeTheme(dark: Boolean) {
        if (!::navFrame.isInitialized) return
        navFrame.setBackgroundColor(if (dark) Color.rgb(12, 20, 26) else WHITE)
        navDivider.setBackgroundColor(if (dark) Color.rgb(48, 67, 77) else Color.rgb(229, 235, 241))
        if (Build.VERSION.SDK_INT >= 35) {
            window.navigationBarColor = Color.TRANSPARENT
            window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else {
            window.navigationBarColor = if (dark) Color.rgb(12, 20, 26) else WHITE
            window.decorView.systemUiVisibility = if (dark || Build.VERSION.SDK_INT < 26) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        refreshTabs()
    }

    private fun updateTitle() {
        if (!::title.isInitialized) return
        val stationCall = HamlogSessionProfile.validCallsign(
            getSharedPreferences(HamlogSessionProfile.PREFS, MODE_PRIVATE)
                .getString(HamlogSessionProfile.STATION_CALLSIGN, "").orEmpty()
        ).orEmpty()
        title.text = if (stationCall.isNotBlank()) "Позывной · ${stationCall.uppercase()}" else when {
            activeUrl.contains("onlinedigi") -> "Онлайн журнал DIGI"
            activeUrl.contains("awards") -> "Награды и достижения"
            activeUrl.contains("ontheair") -> "Активность в эфире"
            activeUrl.contains("news") -> "Новости сообщества"
            activeUrl.contains("qa") -> "Помощь и ответы"
            activeUrl.contains("account") -> "Ваш журнал QSO"
            else -> "Радиолюбительский журнал"
        }
        refreshTabs()
    }

    private fun showMore() {
        data class SectionItem(val icon: Int, val title: String, val subtitle: String = "", val url: String = "", val action: String = "url")
        val dark = getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).getBoolean(DARK_THEME_KEY, false)
        val panelColor = if (dark) Color.rgb(19, 31, 39) else WHITE
        val rowColor = if (dark) Color.rgb(29, 45, 54) else Color.rgb(247, 250, 251)
        val iconColor = if (dark) Color.rgb(35, 59, 68) else Color.rgb(230, 243, 244)
        val primaryText = if (dark) Color.rgb(235, 243, 247) else NAVY
        val secondaryText = if (dark) Color.rgb(165, 184, 196) else MUTED
        val groups = listOf(
            "ЖУРНАЛ" to listOf(
                SectionItem(R.drawable.fa_home, "Главная", "Статистика и карта QSO", "https://hamlog.online/account/"),
                SectionItem(R.drawable.fa_headset, "Онлайн журнал", "Ввод связей и список QSO", "https://hamlog.online/account/online.php"),
                SectionItem(R.drawable.fa_laptop_code, "Онлайн журнал DIGI", "FT8, декодер и цифровые режимы", "https://hamlog.online/account/onlinedigi.php"),
                SectionItem(R.drawable.fa_flag_checkered, "Журнал соревнований", "Контестовый журнал", "https://hamlog.online/account/onlinecontest.php"),
                SectionItem(R.drawable.fa_inbox, "HQSL", "Входящие электронные QSL", "https://hamlog.online/account/inbound.php"),
                SectionItem(R.drawable.fa_id_card, "QSL по почте", "Бумажные карточки", "https://hamlog.online/account/qslbymail.php"),
                SectionItem(R.drawable.fa_address_card, "Мои позывные", "Активные и прошлые позывные", "https://hamlog.online/account/calls.php"),
                SectionItem(R.drawable.fa_comments, "Чат", "Сообщения и комнаты", "https://hamlog.online/account/chat.php"),
                SectionItem(R.drawable.fa_users, "Моя команда", "Командные журналы", "https://hamlog.online/account/teams.php")
            ),
            "ЭФИР И НАГРАДЫ" to listOf(
                SectionItem(R.drawable.fa_award, "Дипломы", "Прогресс и подтверждённые связи", "https://hamlog.online/account/awards.php"),
                SectionItem(R.drawable.fa_broadcast_tower, "В эфире", "Активность операторов", "https://hamlog.online/account/ontheair.php"),
                SectionItem(R.drawable.fa_trophy, "Клубы", "Клубные журналы", "https://hamlog.online/account/clubs.php"),
                SectionItem(R.drawable.fa_tree, "Я — активатор", "Управление активностями", "https://hamlog.online/account/awards.php?tc"),
                SectionItem(R.drawable.fa_globe_americas, "DXCC", "Страны и подтверждения", "https://hamlog.online/account/dxcc.php"),
                SectionItem(R.drawable.fa_globe, "WAZ · зоны CQ", "Статистика по зонам", "https://hamlog.online/account/waz.php")
            ),
            "ИНСТРУМЕНТЫ" to listOf(
                SectionItem(R.drawable.fa_file_download, "Импорт LoTW", "Загрузка подтверждений", "https://hamlog.online/account/import.php"),
                SectionItem(R.drawable.fa_robot, "HAMLOG Agent", "Приём записанных QSO из WSJT-X на ПК", action = "agent"),
                SectionItem(R.drawable.fa_sliders_h, "Настройки", "Аккаунт и безопасность", "https://hamlog.online/account/settings.php"),
                SectionItem(R.drawable.fa_star, "Подписка", "Тариф и возможности", "https://hamlog.online/account/subscription.php")
            ),
            "ПОМОЩЬ И ИНФОРМАЦИЯ" to listOf(
                SectionItem(R.drawable.fa_cart_arrow_down, "Магазин HAMLOG", url = "https://hamlog.online/store/"),
                SectionItem(R.drawable.fa_code, "Разработчикам", "API и интеграции", "https://hamlog.online/account/api.php"),
                SectionItem(R.drawable.fa_envelope, "Поддержка", "Обратиться в поддержку", "https://hamlog.online/account/support.php"),
                SectionItem(R.drawable.fa_book_open, "Документация", "Руководства HAMLOG", "https://hamlog.online/account/docs.php"),
                SectionItem(R.drawable.fa_comment_alt, "Новости", "Обновления платформы", "https://hamlog.online/news/"),
                SectionItem(R.drawable.fa_question_circle, "Вопросы и ответы", url = "https://hamlog.online/qa"),
                SectionItem(R.drawable.fa_mobile_alt, "О приложении", "Версия, назначение и сведения о HAMLOG Online", action = "about_app"),
                SectionItem(R.drawable.fa_file_download, "Обновление приложения", "Проверить и установить новую версию", action = "app_update"),
                SectionItem(R.drawable.fa_info, "О проекте HAMLOG", url = "https://hamlog.online/about")
            )
        )

        val dialog = Dialog(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(panelColor, 24)
            setPadding(dp(18), dp(12), dp(18), dp(10))
        }
        val handle = View(this).apply { background = rounded(Color.rgb(199, 211, 219), 4) }
        panel.addView(handle, LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER; bottomMargin = dp(12) })
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        heading.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply { text = "Все разделы"; textSize = 20f; setTextColor(primaryText); setTypeface(null, Typeface.BOLD) })
            addView(TextView(this@MainActivity).apply { text = "Журнал, эфир, инструменты и помощь"; textSize = 13f; setTextColor(secondaryText) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(TextView(this).apply {
            text = "×"; textSize = 28f; gravity = Gravity.CENTER; setTextColor(secondaryText)
            contentDescription = "Закрыть список разделов"
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        panel.addView(heading)

        val scroll = ScrollView(this).apply {
            clipToPadding = false
            setPadding(0, dp(6), 0, dp(12))
            setOnScrollChangeListener { _, _, scrollY, _, _ -> moreMenuScrollPosition = scrollY }
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        groups.forEach { (groupTitle, items) ->
            list.addView(TextView(this).apply {
                text = groupTitle; textSize = 11f; setTextColor(TEAL); setTypeface(null, Typeface.BOLD)
                letterSpacing = 0.08f; setPadding(dp(4), dp(14), dp(4), dp(5))
            })
            items.forEach { item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(58); setPadding(dp(8), dp(6), dp(8), dp(6))
                    background = rounded(rowColor, 12)
                    isFocusable = true; isClickable = true
                    contentDescription = listOf(item.title, item.subtitle).filter { it.isNotBlank() }.joinToString(". ")
                    setOnClickListener {
                        dialog.dismiss()
                        when (item.action) {
                            "agent" -> startActivity(Intent(this@MainActivity, AgentActivity::class.java))
                            "about_app" -> showAboutApp()
                            "app_update" -> checkForAppUpdate()
                            else -> navigate(item.url)
                        }
                    }
                }
                row.addView(ImageView(this).apply {
                    setImageResource(item.icon)
                    imageTintList = android.content.res.ColorStateList.valueOf(TEAL)
                    contentDescription = item.title
                    background = rounded(iconColor, 10)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })
                row.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(this@MainActivity).apply { text = item.title; textSize = 15f; setTextColor(primaryText); setTypeface(null, Typeface.BOLD) })
                    if (item.subtitle.isNotBlank()) addView(TextView(this@MainActivity).apply { text = item.subtitle; textSize = 12f; setTextColor(secondaryText) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })
            }
        }
        scroll.addView(list)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        scroll.post { scroll.scrollTo(0, moreMenuScrollPosition) }
        dialog.setContentView(panel)
        dialog.setCancelable(true)
        dialog.show()
        dialog.window?.let { window ->
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.setLayout(-1, (resources.displayMetrics.heightPixels * .84f).toInt())
            window.setGravity(Gravity.BOTTOM)
        }
    }

    private fun startQsoEntry() {
        if (!::web.isInitialized) {
            startActivity(Intent(this, QsoEntryActivity::class.java))
            return
        }
        web.evaluateJavascript(STATION_PROFILE_SCRIPT) { result ->
            saveStationProfile(result)
            startActivity(Intent(this, QsoEntryActivity::class.java))
        }
    }

    private fun syncStationProfile(view: WebView) {
        view.evaluateJavascript(STATION_PROFILE_SCRIPT) { result ->
            if (saveStationProfile(result)) updateTitle()
        }
    }

    private fun saveStationProfile(serialized: String?): Boolean {
        val json = runCatching { JSONTokener(serialized ?: "null").nextValue() as? String }.getOrNull() ?: return false
        val profile = runCatching { JSONObject(json) }.getOrNull() ?: return false
        val call = profile.optString("call").trim().uppercase()
        if (HamlogSessionProfile.validCallsign(call) == null) {
            val prefs = getSharedPreferences(HamlogSessionProfile.PREFS, MODE_PRIVATE)
            val previous = prefs.getString(HamlogSessionProfile.STATION_CALLSIGN, "").orEmpty()
            if (previous.isNotBlank() && HamlogSessionProfile.validCallsign(previous) == null) {
                prefs.edit().remove(HamlogSessionProfile.STATION_CALLSIGN).remove(HamlogSessionProfile.STATION_OPERATOR).apply()
            }
            return false
        }
        val operator = profile.optString("operator").trim().uppercase()
        val locator = profile.optString("locator").trim().uppercase()
        val calls = JSONArray()
        val seenCalls = mutableSetOf<String>()
        val stationCalls = profile.optJSONArray("calls")
        if (stationCalls != null) for (index in 0 until stationCalls.length()) {
            val candidate = HamlogSessionProfile.validCallsign(stationCalls.optString(index)) ?: continue
            if (seenCalls.add(candidate)) calls.put(candidate)
        }
        if (seenCalls.add(call)) calls.put(call)
        val preferences = getSharedPreferences(HamlogSessionProfile.PREFS, MODE_PRIVATE).edit()
            .putString(HamlogSessionProfile.STATION_CALLSIGN, call)
            .putString(HamlogSessionProfile.STATION_CALLSIGNS, calls.toString())
        if (operator.matches(Regex("(?=.*[A-Z])[A-Z0-9/]{1,20}"))) {
            preferences.putString(HamlogSessionProfile.STATION_OPERATOR, operator)
        }
        if (locator.matches(Regex("[A-R]{2}[0-9]{2}(?:[A-X]{2}(?:[0-9]{2}(?:[A-X]{2})?)?)?"))) {
            preferences.putString(HamlogSessionProfile.STATION_LOCATOR, locator)
        }
        preferences.apply()
        return true
    }

    private fun handleAgentIntent(intent: Intent?) {
        val data = intent?.data?.takeIf { it.scheme == "hamlogagent" } ?: return
        processAgentKey(data)
    }

    private fun processAgentKey(uri: Uri) {
        if (!uri.scheme.equals("hamlogagent", ignoreCase = true)) return
        val action = uri.host ?: uri.path?.trim('/')?.substringBefore('/') ?: uri.schemeSpecificPart.substringBefore('?').trim('/')
        if (!action.equals("setapikey", ignoreCase = true)) return
        val keyName = uri.queryParameterNames.firstOrNull { it.equals("apikey", ignoreCase = true) }
        val key = keyName?.let { uri.getQueryParameter(it) }?.trim().orEmpty()
        if (key.isBlank() || key.length > 512) {
            Toast.makeText(this, "В ссылке HAMLOG не найден действующий ключ", Toast.LENGTH_LONG).show()
            return
        }
        if (key == AgentKeyStore.read(this)) {
            startActivity(Intent(this, AgentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            return
        }
        agentKeyExecutor.execute {
            val checkedKey = runCatching { HamlogAgentApi.checkKey(key) }
            checkedKey.exceptionOrNull()?.let { Log.e("HamlogAgent", "HAMLOG API key-status request failed", it) }
            val callsign = checkedKey.getOrNull()
            val failureReason = checkedKey.exceptionOrNull()?.message
                ?.filterNot(Char::isISOControl)?.take(180)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (callsign.isNullOrBlank()) {
                    val reason = failureReason?.takeIf(String::isNotBlank)
                    val message = if (reason == null) "HAMLOG не подтвердил ключ. Он не сохранён."
                        else "Проверка HAMLOG не прошла: $reason. Ключ не сохранён."
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                android.app.AlertDialog.Builder(this)
                    .setTitle("Подключить HAMLOG Agent?")
                    .setMessage("Ключ проверен и относится к аккаунту $callsign. Сохранить его на этом устройстве?")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Подключить") { _, _ ->
                        AgentKeyStore.save(this, key)
                        AgentState.prefs(this).edit().putString("status", "Ключ проверен · можно запустить приём")
                            .putString("callsign", callsign).putBoolean("authorized", true).apply()
                        sendBroadcast(Intent(AgentState.ACTION_STATUS).setPackage(packageName))
                        startActivity(Intent(this, AgentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                    }
                    .show()
            }
        }
    }

    private fun navigate(url: String) {
        activeUrl = url; web.loadUrl(url); updateTitle()
    }

    private fun openHome() {
        val homeUrl = "https://hamlog.online/account/"
        val currentUrl = activeUrl.ifBlank { web.url.orEmpty() }
        val currentPath = runCatching { Uri.parse(currentUrl).path.orEmpty().trimEnd('/') }.getOrDefault("")
        if (currentPath == "/account" && currentUrl.contains("login.php", ignoreCase = true).not()) {
            web.evaluateJavascript("window.scrollTo({top:0,behavior:'smooth'})", null)
        } else {
            navigate(homeUrl)
        }
    }

    private fun startProgressTimeout(url: String) {
        cancelProgressTimeout()
        progressPageToken = url
        progressTimedOut = false
        progress.visibility = View.VISIBLE
        val timeout = Runnable {
            if (progressPageToken == url && progress.visibility == View.VISIBLE) {
                progressTimedOut = true
                progress.visibility = View.GONE
                setPageLoadInProgress(false)
                // The text is already on screen: let slow images and scripts finish on a weak network.
                if (web.visibility == View.VISIBLE) return@Runnable
                web.stopLoading()
                web.visibility = View.VISIBLE
                Toast.makeText(this, "Страница HAMLOG загружается дольше обычного. Можно повторить загрузку кнопкой ↻ или открыть главную.", Toast.LENGTH_LONG).show()
            }
        }
        progressTimeout = timeout
        mainHandler.postDelayed(timeout, PAGE_LOAD_TIMEOUT_MS)
    }

    private fun cancelProgressTimeout() {
        progressTimeout?.let(mainHandler::removeCallbacks)
        progressTimeout = null
        progressPageToken = null
    }

    private fun setPageLoadInProgress(loading: Boolean) {
        pageLoadInProgress = loading
        if (::refreshButton.isInitialized) {
            refreshButton.alpha = if (loading) 0.62f else 1f
            refreshButton.contentDescription = if (loading) "Страница HAMLOG загружается" else "Обновить текущую страницу HAMLOG"
        }
    }

    private fun handleWebNavigation(view: WebView, uri: Uri, isMainFrame: Boolean): Boolean {
        if (uri.scheme.equals("hamlogagent", ignoreCase = true)) {
            if (isMainFrame && isTrustedHamlog(Uri.parse(view.url ?: ""))) processAgentKey(uri)
            return true
        }
        if (isWebUri(uri)) {
            if (isMainFrame) {
                activeUrl = uri.toString()
                updateTitle()
            }
            return false
        }
        openSystemUri(uri)
        return true
    }

    private fun showAboutApp() {
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "неизвестно"
        val dark = getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).getBoolean(DARK_THEME_KEY, false)
        val message = "HAMLOG Online · версия $version\n" +
            "Мобильное приложение-компаньон к HAMLOG.online. Оно помогает работать с радиолюбительским журналом на телефоне.\n\n" +
            "ЧТО ЗДЕСЬ ЕСТЬ\n" +
            "Журнал QSO, цифровой журнал DIGI, входящие HQSL, дипломы, эфир, чаты и настройки аккаунта. В HQSL можно просматривать карточки, отмечать их просмотренными, отклонять и скачивать. Основные разделы сайта открываются внутри приложения.\n\n" +
            "КАК НАЧАТЬ\n" +
            "Войдите в свой аккаунт HAMLOG. Приложение использует эту сессию для разделов журнала. Быстрый ввод QSO доступен на нижней панели; позывной станции берётся из вашего аккаунта.\n\n" +
            "HAMLOG AGENT\n" +
            "HAMLOG Agent нужен, когда WSJT-X работает на отдельном компьютере: он принимает уже записанные QSO по локальной Wi‑Fi сети и отправляет их в HAMLOG через интернет. Для этого авторизуйте ключ в разделе «Ещё» → «HAMLOG Agent», затем подключите телефон и компьютер к одной Wi‑Fi сети и укажите IP с портом телефона в WSJT-X → Settings → Reporting → UDP Server. Эта функция не запускает WSJT-X, не декодирует FT8 и не управляет трансивером.\n\n" +
            "Если компьютера нет, приёмник Agent запускать не нужно: создайте связь через «Новую QSO». Для отправки нужен подключённый ключ HAMLOG. Без интернета сохраните завершённую связь кнопкой «Сохранить на телефоне и отправить позже» — QSO хранится в зашифрованной очереди на этом устройстве. Когда сеть появится, откройте очередь и отправьте запись вручную. В фоне приложение не отправляет QSO автоматически. Если ответ HAMLOG потерялся, сначала проверьте журнал, прежде чем отправлять запись повторно.\n\n" +
            "ДАННЫЕ И ДОСТУПЫ\n" +
            "Журнал и карточки загружаются из вашего аккаунта HAMLOG. Сессия сайта хранится на устройстве. Ключ Agent проверяется HAMLOG и защищён хранилищем Android. Доступ к файлам, геолокации или микрофону запрашивается только при использовании соответствующей функции.\n\n" +
            "Обновление приложения: «Все разделы» → «Обновление приложения».\n\n" +
            "Поддержка: меню «Ещё» → «Поддержка»."
        android.app.AlertDialog.Builder(this)
            .setTitle("О приложении")
            .setMessage(message)
            .setPositiveButton("Открыть HAMLOG") { _, _ -> navigate("https://hamlog.online/account/") }
            .setNegativeButton("Закрыть", null)
            .create().apply {
                setOnShowListener {
                    val primary = if (dark) Color.rgb(109, 213, 231) else BLUE
                    val secondary = if (dark) Color.rgb(173, 192, 202) else MUTED
                    getButton(android.app.AlertDialog.BUTTON_POSITIVE).setTextColor(primary)
                    getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setTextColor(secondary)
                    findViewById<TextView>(android.R.id.message)?.setTextColor(if (dark) Color.rgb(235, 243, 247) else NAVY)
                }
                show()
            }
    }

    private data class AppUpdate(
        val version: String,
        val apkUrl: String,
        val sha256: String?,
        val notes: String,
    )

    private var pendingUpdateInstall: File? = null

    private fun checkForAppUpdate() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Проверка обновлений")
            .setMessage("Проверяю официальный GitHub-релиз HAMLOG Online…")
            .setNegativeButton("Отмена") { shown, _ -> shown.cancel() }
            .create()
        val cancelled = AtomicBoolean(false)
        dialog.setOnCancelListener { cancelled.set(true) }
        dialog.show()
        updateExecutor.execute {
            if (cancelled.get()) return@execute
            val result = runCatching { fetchLatestUpdate() }
            mainHandler.post {
                if (isFinishing || isDestroyed || cancelled.get()) return@post
                dialog.dismiss()
                result.fold(
                    onSuccess = { update ->
                        if (update == null) {
                            AlertDialog.Builder(this)
                                .setTitle("Обновлений нет")
                                .setMessage("У вас установлена последняя версия HAMLOG Online.")
                                .setPositiveButton("Понятно", null)
                                .show()
                        } else {
                            val notes = update.notes.take(800).trim()
                            AlertDialog.Builder(this)
                                .setTitle("Доступна версия ${update.version}")
                                .setMessage(buildString {
                                    append("Загрузить обновление с GitHub и открыть системное подтверждение установки?")
                                    if (notes.isNotEmpty()) append("\n\nИзменения:\n").append(notes)
                                })
                                .setNegativeButton("Позже", null)
                                .setPositiveButton("Скачать и установить") { _, _ -> downloadAndInstallUpdate(update) }
                                .show()
                        }
                    },
                    onFailure = { error ->
                        AlertDialog.Builder(this)
                            .setTitle("Не удалось проверить обновления")
                            .setMessage(error.message ?: "Проверьте подключение к интернету и повторите попытку.")
                            .setPositiveButton("Повторить") { _, _ -> checkForAppUpdate() }
                            .setNegativeButton("Закрыть", null)
                            .show()
                    }
                )
            }
        }
    }

    private fun fetchLatestUpdate(): AppUpdate? {
        val api = URL(GITHUB_LATEST_RELEASE)
        val payload = api.openConnection() as HttpURLConnection
        val release = payload.useConnection { connection ->
            connection.requestMethod = "GET"
            connection.connectTimeout = 12_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "HAMLOG-Online-Android")
            if (connection.responseCode !in 200..299) throw IOException("GitHub вернул HTTP ${connection.responseCode}.")
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        }
        if (release.optBoolean("draft", true) || release.optBoolean("prerelease", true)) {
            throw IOException("Последняя публикация ещё не является стабильным релизом.")
        }
        val tag = release.optString("tag_name")
        val version = tag.removePrefix("v")
        if (!version.matches(Regex("\\d+(?:\\.\\d+){1,3}"))) throw IOException("Неверный номер версии релиза.")
        val current = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        if (compareVersions(version, current) <= 0) return null

        val assets = release.optJSONArray("assets") ?: throw IOException("В релизе нет APK-файла.")
        val apkName = "HAMLOG-Online-$version.apk"
        val asset = (0 until assets.length()).asSequence()
            .map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name") == apkName }
            ?: throw IOException("В релизе не найден $apkName.")
        val apkUrl = asset.optString("browser_download_url")
        val uri = Uri.parse(apkUrl)
        if (uri.scheme != "https" || uri.host != "github.com") throw IOException("APK указан на недоверенном адресе.")
        val digest = asset.optString("digest").removePrefix("sha256:").takeIf { it.matches(Regex("[a-fA-F0-9]{64}")) }
        return AppUpdate(version, apkUrl, digest, release.optString("body"))
    }

    private fun compareVersions(first: String, second: String): Int {
        val a = first.split('.').map { it.toIntOrNull() ?: 0 }
        val b = second.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(a.size, b.size)) {
            val compared = (a.getOrElse(index) { 0 }).compareTo(b.getOrElse(index) { 0 })
            if (compared != 0) return compared
        }
        return 0
    }

    private fun downloadAndInstallUpdate(update: AppUpdate) {
        val progress = AlertDialog.Builder(this)
            .setTitle("Загрузка обновления")
            .setMessage("Загружаю ${update.version} с GitHub…")
            .setNegativeButton("Отмена") { shown, _ -> shown.cancel() }
            .create()
        // A stray tap outside must not abort the download; the button and Back still do.
        progress.setCanceledOnTouchOutside(false)
        val cancelled = AtomicBoolean(false)
        progress.setOnCancelListener { cancelled.set(true) }
        progress.show()
        updateExecutor.execute {
            val result = runCatching { downloadAndVerifyUpdate(update, cancelled) }
            mainHandler.post {
                if (isFinishing || isDestroyed || cancelled.get()) return@post
                progress.dismiss()
                result.fold(
                    onSuccess = { installUpdate(it) },
                    onFailure = { error ->
                        AlertDialog.Builder(this)
                            .setTitle("Обновление не загружено")
                            .setMessage(error.message ?: "Проверьте интернет и попробуйте ещё раз.")
                            .setPositiveButton("Понятно", null)
                            .show()
                    }
                )
            }
        }
    }

    private fun downloadAndVerifyUpdate(update: AppUpdate, cancelled: AtomicBoolean): File {
        val directory = File(filesDir, "updates").apply { if (!exists() && !mkdirs()) throw IOException("Не удалось подготовить каталог обновления.") }
        // Earlier updates are never needed again and would keep taking up storage.
        directory.listFiles()?.forEach { it.delete() }
        val apk = File(directory, "hamlog-${update.version}.apk")
        val connection = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "HAMLOG-Online-Android")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        connection.useConnection { conn ->
            if (conn.responseCode !in 200..299) throw IOException("GitHub вернул HTTP ${conn.responseCode} при загрузке APK.")
            val finalUri = Uri.parse(conn.url.toString())
            if (finalUri.scheme != "https" || finalUri.host !in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")) {
                throw IOException("Загрузка была перенаправлена на недоверенный сервер.")
            }
            val expectedLength = conn.contentLengthLong
            if (expectedLength > MAX_UPDATE_APK_BYTES) throw IOException("Размер APK превышает допустимый предел.")
            var total = 0L
            conn.inputStream.use { input ->
                FileOutputStream(apk).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        if (cancelled.get()) throw IOException("Загрузка отменена.")
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_UPDATE_APK_BYTES) throw IOException("Размер APK превышает допустимый предел.")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (expectedLength >= 0 && total != expectedLength) throw IOException("Загрузка APK завершилась не полностью.")
        }
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (update.sha256 != null && !actualSha.equals(update.sha256, ignoreCase = true)) {
            apk.delete()
            throw IOException("Контрольная сумма APK не совпала; установка отменена.")
        }
        // Android 9–10 read the certificates of an APK file only when GET_SIGNATURES is requested too.
        @Suppress("DEPRECATION")
        val signingFlags = PackageManager.GET_SIGNATURES or
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0
        val archive = packageManager.getPackageArchiveInfo(apk.absolutePath, signingFlags)
            ?: run { apk.delete(); throw IOException("Загруженный файл не является Android-приложением.") }
        if (archive.packageName != packageName) {
            apk.delete()
            throw IOException("APK принадлежит другому приложению; установка отменена.")
        }
        if (archive.versionName != update.version) {
            apk.delete()
            throw IOException("Номер версии APK не совпадает с версией релиза.")
        }
        val installed = packageManager.getPackageInfo(packageName, signingFlags)
        val archiveVersionCode = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        val installedVersionCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        if (archiveVersionCode <= installedVersionCode) {
            apk.delete()
            throw IOException("Версия загруженного APK не новее установленной.")
        }
        val archivedSignatures = if (Build.VERSION.SDK_INT >= 28) {
            archive.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
        } else {
            @Suppress("DEPRECATION") archive.signatures?.map { it.toCharsString() }?.toSet().orEmpty()
        }
        val installedSignatures = if (Build.VERSION.SDK_INT >= 28) {
            installed.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
        } else {
            @Suppress("DEPRECATION") installed.signatures?.map { it.toCharsString() }?.toSet().orEmpty()
        }
        if (archivedSignatures.isEmpty() || installedSignatures.isEmpty() || archivedSignatures != installedSignatures) {
            apk.delete()
            throw IOException("Подпись APK отличается от установленной версии; обновление отклонено.")
        }
        return apk
    }

    private fun installUpdate(apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingUpdateInstall = apk
            val settings = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            startActivityForResult(settings, UPDATE_PERMISSION_REQUEST)
            Toast.makeText(this, "Разрешите установку обновлений для HAMLOG Online, затем подтвердите установку.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val installer = packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(packageName)
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("hamlog-update.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val callback = Intent(this, UpdateInstallReceiver::class.java)
                val pending = PendingIntent.getBroadcast(
                    this,
                    UPDATE_INSTALL_REQUEST,
                    callback,
                    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
                )
                session.commit(pending.intentSender)
            }
            // The installer session holds its own copy.
            apk.delete()
            Toast.makeText(this, "APK готов. Подтвердите обновление в окне Android.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            AlertDialog.Builder(this)
                .setTitle("Не удалось открыть установщик")
                .setMessage(error.message ?: "Повторите попытку.")
                .setPositiveButton("Закрыть", null)
                .show()
        }
    }

    private fun adjustTextZoom(change: Int) {
        textZoomPercent = (textZoomPercent + change).coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
        if (::web.isInitialized) {
            web.settings.textZoom = textZoomPercent
            syncTextZoomToWebView(web)
        }
        getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).edit().putInt(TEXT_ZOOM_KEY, textZoomPercent).apply()
        refreshZoomControls()
        Toast.makeText(this, "Размер текста: $textZoomPercent%", Toast.LENGTH_SHORT).show()
        zoomInButton.announceForAccessibility("Размер текста $textZoomPercent процентов")
    }

    private fun refreshZoomControls() {
        if (!::zoomOutButton.isInitialized || !::zoomInButton.isInitialized) return
        zoomOutButton.contentDescription = "Уменьшить текст. Сейчас $textZoomPercent процентов"
        zoomInButton.contentDescription = "Увеличить текст. Сейчас $textZoomPercent процентов"
        zoomOutButton.isEnabled = textZoomPercent > MIN_TEXT_ZOOM
        zoomInButton.isEnabled = textZoomPercent < MAX_TEXT_ZOOM
        zoomOutButton.alpha = if (zoomOutButton.isEnabled) 1f else 0.45f
        zoomInButton.alpha = if (zoomInButton.isEnabled) 1f else 0.45f
    }

    private fun openSystemUri(uri: Uri) {
        try {
            val parsed = if (uri.scheme.equals("intent", ignoreCase = true)) Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME) else null
            if (parsed?.component != null || parsed?.selector != null) throw SecurityException("Unsupported explicit intent")
            val target = parsed?.data ?: uri
            if (isWebUri(target)) {
                loadWebUri(target)
                return
            }
            val packageNameFromLink = parsed?.`package`
            if (packageNameFromLink != null && packageNameFromLink != WW_PASS_PACKAGE) throw SecurityException("Untrusted app target")
            val intent = when (target.scheme?.lowercase()) {
                "mailto", "tel", "geo" -> Intent(Intent.ACTION_VIEW, target)
                "wwpass" -> Intent(Intent.ACTION_VIEW, target).setPackage(WW_PASS_PACKAGE)
                else -> throw SecurityException("Unsupported URI scheme")
            }.addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (_: Exception) {
            val scheme = if (uri.scheme.equals("intent", ignoreCase = true)) runCatching { Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).data?.scheme }.getOrNull() else uri.scheme
            if (scheme.equals("wwpass", ignoreCase = true)) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Нужно приложение WWPass Key")
                    .setMessage("Чтобы войти в журнал HAMLOG, установите WWPass Key, затем вернитесь сюда и нажмите «Войти с WWPass». Сессия браузера в приложении не используется.")
                    .setPositiveButton("Установить") { _, _ ->
                        val store = Uri.parse("https://play.google.com/store/apps/details?id=com.wwpass.android.passkey")
                        loadWebUri(store)
                    }
                    .setNegativeButton("Позже", null)
                    .show()
            } else {
                Toast.makeText(this, "Не удалось выполнить это действие", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun loadWebUri(uri: Uri) {
        if (!isWebUri(uri)) return
        activeUrl = uri.toString()
        updateTitle()
        web.loadUrl(activeUrl)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun clearOldTransportData() {
        listOf("hamlog_wdtt_secure", "hamlog_wdtt_runtime", "hamlog_hysteria_cache")
            .forEach(::deleteSharedPreferences)
        java.io.File(filesDir, "hysteria-client.yaml").delete()
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("hamlog-hysteria-cache") }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("activeUrl", activeUrl); web.saveState(outState); super.onSaveInstanceState(outState) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_AGENT_AUTH) {
            activeUrl = AGENT_AUTH_URL
            web.loadUrl(AGENT_AUTH_URL)
        }
        handleAgentIntent(intent)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_PICKER_REQUEST) {
            val result = if (resultCode == RESULT_OK) WebChromeClient.FileChooserParams.parseResult(resultCode, data) else null
            fileCallback?.onReceiveValue(result)
            fileCallback = null
        } else if (requestCode == UPDATE_PERMISSION_REQUEST) {
            val apk = pendingUpdateInstall
            pendingUpdateInstall = null
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                apk?.let(::installUpdate)
            } else {
                Toast.makeText(this, "Разрешение не выдано. Обновление не установлено.", Toast.LENGTH_LONG).show()
            }
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == GEO_REQUEST) {
            val granted = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
            geoCallback?.invoke(geoOrigin ?: "", granted, false)
            geoCallback = null
            geoOrigin = null
        } else if (requestCode == AUDIO_REQUEST) {
            audioPermissionRequestInFlight = false
            val pending = pendingWebAudioPermissionRequests.toList()
            pendingWebAudioPermissionRequests.clear()
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            pending.forEach { request ->
                if (granted) {
                    val resources = request.resources.filter { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }.toTypedArray()
                    if (resources.isNotEmpty()) request.grant(resources) else request.deny()
                } else request.deny()
            }
            if (!granted && pending.isNotEmpty()) {
                Toast.makeText(this, "Без доступа к микрофону HAMLOG DIGI не сможет принимать аудио", Toast.LENGTH_LONG).show()
                if (!shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO)) {
                    showAudioPermissionSettingsDialog()
                }
            }
        }
    }

    private fun showAudioPermissionSettingsDialog() {
        audioPermissionRequestInFlight = false
        AlertDialog.Builder(this)
            .setTitle("Нужен микрофон")
            .setMessage("Разрешите HAMLOG Online доступ к микрофону для приёма в цифровом журнале. Откройте настройки приложения и включите разрешение «Микрофон».")
            .setNegativeButton("Не сейчас") { _, _ ->
                pendingWebAudioPermissionRequests.toList().forEach { it.deny() }
                pendingWebAudioPermissionRequests.clear()
            }
            .setPositiveButton("Открыть настройки") { _, _ ->
                pendingWebAudioPermissionRequests.toList().forEach { it.deny() }
                pendingWebAudioPermissionRequests.clear()
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .setOnCancelListener {
                pendingWebAudioPermissionRequests.toList().forEach { it.deny() }
                pendingWebAudioPermissionRequests.clear()
            }
            .show()
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() = handleBackPressed()

    private fun handleBackPressed() {
        if (::web.isInitialized && isTrustedHamlog(Uri.parse(web.url.orEmpty()))) {
            web.evaluateJavascript(
                "(function(){var modal=document.querySelector('.modal.show');if(!modal)return false;" +
                    "if(window.jQuery&&window.jQuery.fn&&window.jQuery.fn.modal){window.jQuery(modal).modal('hide');}" +
                    "else{modal.classList.remove('show');modal.style.display='none';document.body.classList.remove('modal-open');" +
                    "document.querySelectorAll('.modal-backdrop').forEach(function(backdrop){backdrop.remove();});}" +
                    "return true;})()"
            ) { modalClosed ->
                if (modalClosed != "true") goBackOrExit()
            }
        } else {
            goBackOrExit()
        }
    }

    private fun goBackOrExit() {
        if (::web.isInitialized && web.canGoBack()) {
            web.goBack()
            activeUrl = web.url ?: activeUrl
            updateTitle()
        } else {
            finish()
        }
    }

    private fun injectMobileEnhancements(view: WebView, url: String) {
        if (!isTrustedHamlog(Uri.parse(url))) {
            view.visibility = View.VISIBLE
            return
        }
        view.evaluateJavascript(MOBILE_LAYOUT_SCRIPT) {
            if (!isFinishing && !isDestroyed && view === web && view.url == url) {
                view.visibility = View.VISIBLE
            }
        }
        view.evaluateJavascript(MOBILE_PAGE_FIXES_SCRIPT, null)
        syncTextZoomToWebView(view)
        view.evaluateJavascript(MOBILE_ASSISTANT_FOCUS_SCRIPT, null)
        if (Uri.parse(url).path.equals("/account/calls.php", ignoreCase = true)) {
            view.evaluateJavascript(MOBILE_CALLS_TAB_STATE_SCRIPT, null)
        }
        view.evaluateJavascript(MOBILE_SCROLL_POSITION_SCRIPT, null)
        view.evaluateJavascript(MOBILE_FOCUS_SCRIPT, null)
        if (Uri.parse(url).path.equals("/account/chat.php", ignoreCase = true)) {
            view.evaluateJavascript(MOBILE_CHAT_FOCUS_SCRIPT, null)
            view.evaluateJavascript(MOBILE_CHAT_LANGUAGE_SCRIPT, null)
        }
        syncStationProfile(view)
    }

    private fun syncTextZoomToWebView(view: WebView) {
        val ratio = textZoomPercent / 100.0
        val largeText = textZoomPercent >= 150
        view.evaluateJavascript(
            "document.documentElement.style.setProperty('--hamlog-text-zoom', '$ratio'); " +
                "document.documentElement.classList.toggle('hamlog-mobile-large-text', $largeText)",
            null
        )
    }

    override fun onDestroy() {
        cancelProgressTimeout()
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(systemBackCallback)
        if (::web.isInitialized) web.destroy()
        agentKeyExecutor.shutdownNow()
        downloadExecutor.shutdownNow()
        updateExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_AGENT_AUTH = "online.hamlog.mobile.action.AGENT_AUTH"
        private const val AGENT_AUTH_URL = "https://hamlog.online/account/agent.php"
        private const val WW_PASS_PACKAGE = "com.wwpass.android.passkey"
        private const val FILE_PICKER_REQUEST = 7001
        private const val GEO_REQUEST = 7002
        private const val AUDIO_REQUEST = 7003
        private const val AUDIO_PERMISSION_PREFS = "web_media_permissions"
        private const val AUDIO_PERMISSION_REQUESTED = "record_audio_requested"
        private const val MAX_DOWNLOAD_BYTES = 32L * 1024L * 1024L
        private const val MAX_UPDATE_APK_BYTES = 64L * 1024L * 1024L
        private const val UPDATE_PERMISSION_REQUEST = 7004
        private const val UPDATE_INSTALL_REQUEST = 7005
        private const val GITHUB_LATEST_RELEASE = "https://api.github.com/repos/dennt86/hamlog.online-app/releases/latest"
        private const val ERROR_PAGE_TITLE = "Страница недоступна"
        private const val PAGE_LOAD_TIMEOUT_MS = 30_000L
        const val DISPLAY_PREFS = "display_preferences"
        private const val RESUME_URL_KEY = "resume_url_after_renderer_exit"
        private const val EXTRA_RESUME_URL = "resume_url_after_renderer_exit"
        const val TEXT_ZOOM_KEY = "text_zoom_percent"
        const val DARK_THEME_KEY = "dark_theme_enabled"
        const val MIN_TEXT_ZOOM = 60
        const val MAX_TEXT_ZOOM = 250
        private const val NAVY = 0xFF091727.toInt()
        private const val BLUE = 0xFF1675A8.toInt()
        private const val TEAL = 0xFF4BC2B1.toInt()
        private const val MUTED = 0xFF667789.toInt()
        private const val WHITE = Color.WHITE
        private fun isTrustedHamlog(uri: Uri): Boolean = uri.scheme.equals("https", ignoreCase = true) &&
            (uri.host.equals("hamlog.online", ignoreCase = true) || uri.host.equals("www.hamlog.online", ignoreCase = true))
        private fun isWebUri(uri: Uri): Boolean = uri.scheme.equals("https", ignoreCase = true)
        private val STATION_PROFILE_SCRIPT = """
            (function() {
              var validCall = function(value) {
                var candidate = (value || '').trim().toUpperCase();
                return /^(?=.*[A-Z])(?=.*[0-9])[A-Z0-9/]{3,20}$/.test(candidate) ? candidate : '';
              };
              var extractCall = function(option) {
                var value = validCall(option.value) || validCall((option.textContent || '').trim());
                if (!value) {
                  var match = (option.textContent || '').toUpperCase().match(/[A-Z0-9/]{3,20}/);
                  value = validCall(match ? match[0] : '');
                }
                return value;
              };
              // Any other list must look like real callsigns only: band and mode filters ("20M", "FT8") do not count.
              var looksLikeStationCall = function(value) {
                return /^(?:[A-Z0-9]+\/)?[A-Z0-9]{1,3}[0-9][A-Z0-9]*[A-Z](?:\/[A-Z0-9]+)?$/.test(value) && !/^[0-9]+(?:MM|CM|M)$/.test(value) &&
                  !/^(?:JT[0-9]+[A-Z]?|FST4W?|Q65[A-E]?|[BQ]?PSK[0-9]+[A-Z]*)$/.test(value);
              };
              var callField = document.querySelector('#usecall') || Array.from(document.querySelectorAll('select')).find(function(select) {
                var found = Array.from(select.options || []).map(extractCall).filter(Boolean);
                return found.length > 0 && found.every(looksLikeStationCall);
              });
              var calls = Array.from(callField?.options || []).map(function(option) {
                return extractCall(option);
              }).filter(function(value, index, all) { return !!value && all.indexOf(value) === index; });
              var selectedOption = callField?.selectedOptions?.[0];
              var selectedValue = selectedOption?.value || '';
              var selectedText = selectedOption?.textContent || selectedValue || callField?.value || '';
              var selectedMatch = selectedText.toUpperCase().match(/[A-Z0-9/]{3,20}/);
              var call = validCall(selectedValue) || validCall(selectedText) || validCall(selectedMatch ? selectedMatch[0] : '');
              if (call && calls.indexOf(call) < 0) calls.unshift(call);
              var operator = document.querySelector('#operator')?.value || '';
              var locator = '';
              var locatorPattern = /^[A-R]{2}[0-9]{2}(?:[A-X]{2}(?:[0-9]{2}(?:[A-X]{2})?)?)?$/i;
              var locatorField = document.querySelector('#mygrid,#my_grid,#qth_locator,#qthlocator,#station_grid,[name="my_gridsquare"],[name="station_grid"]');
              if (locatorField && locatorPattern.test((locatorField.value || '').trim())) locator = locatorField.value.trim();
              if (!locator) {
                var labeled = Array.from(document.querySelectorAll('label')).find(function(label) {
                  return /(?:my\s*)?(?:qth\s*)?(?:locator|grid|локатор)/i.test(label.innerText || label.textContent || '');
                });
                var labeledField = labeled && (document.getElementById(labeled.htmlFor) || labeled.querySelector('input,select'));
                if (labeledField && locatorPattern.test((labeledField.value || '').trim())) locator = labeledField.value.trim();
              }
              if (!call && location.pathname === '/account/') {
                var summary = Array.from(document.querySelectorAll('h1,h2,h3,h4,h5,h6,strong'))
                  .map(function(el) { return (el.innerText || '').trim(); })
                  .find(function(text) { return /(?:Today|Сегодня)/i.test(text) && /UTC/i.test(text); });
                var match = summary && summary.match(/^([A-Z0-9/]{3,20})\s*[·|–—-]/i);
                if (match) call = validCall(match[1]);
              }
              return JSON.stringify({call:call,calls:calls,operator:operator,locator:locator});
            })();
        """.trimIndent()
        private val MOBILE_FOCUS_SCRIPT = """
            (function() {
              document.querySelectorAll('[autofocus]').forEach(function(el) { el.removeAttribute('autofocus'); });
              var active = document.activeElement;
              if (active && active !== document.body && /^(INPUT|TEXTAREA|SELECT)$/.test(active.tagName)) active.blur();
              window.setTimeout(function() {
                var current = document.activeElement;
                if (!current || current === document.body || /^(INPUT|TEXTAREA|SELECT)$/.test(current.tagName)) {
                  if (current && current !== document.body && current.blur) current.blur();
                }
              }, 80);
            })();
        """.trimIndent()

        private val MOBILE_ASSISTANT_FOCUS_SCRIPT = """
            (function() {
              if (!/^\/account\/?$/i.test(location.pathname) || window.__hamlogAssistantFocusGuard) return;
              window.__hamlogAssistantFocusGuard = true;
              var launcherTapAt = 0;
              var directInputTapAt = 0;
              var editable = function(element) {
                return !!element && element.matches('input:not([type="hidden"]):not([type="button"]):not([type="submit"]),textarea,[contenteditable="true"],[role="textbox"]');
              };
              var assistantLauncher = function(target) {
                var element = target;
                for (var depth = 0; element && depth < 7; depth++, element = element.parentElement) {
                  var metadata = [element.id, element.className, element.getAttribute && element.getAttribute('aria-label'),
                    element.getAttribute && element.getAttribute('title'), element.getAttribute && element.getAttribute('data-testid')]
                    .join(' ').toLowerCase();
                  if (/(assistant|chatbot|chat-widget|support|helper|robot|помощник|робот|чат-бот|чат)/i.test(metadata)) return true;
                  var rect = element.getBoundingClientRect && element.getBoundingClientRect();
                  if (!rect || rect.width < 42 || rect.width > 140 || rect.height < 42 || rect.height > 140) continue;
                  var style = window.getComputedStyle(element);
                  if ((style.position === 'fixed' || style.position === 'sticky') &&
                      window.innerWidth - rect.right < 100 && window.innerHeight - rect.bottom < 190) return true;
                }
                return false;
              };
              var markLauncherOpen = function() {
                if (Date.now() - launcherTapAt > 2600 || Date.now() - directInputTapAt < Date.now() - launcherTapAt) return;
                var active = document.activeElement;
                if (editable(active)) active.blur();
              };
              document.addEventListener('pointerdown', function(event) {
                if (editable(event.target)) { directInputTapAt = Date.now(); return; }
                if (assistantLauncher(event.target)) {
                  launcherTapAt = Date.now();
                  [0, 80, 180, 350, 700, 1200, 1800, 2400].forEach(function(delay) {
                    window.setTimeout(markLauncherOpen, delay);
                  });
                }
              }, true);
              document.addEventListener('focusin', function(event) {
                if (!editable(event.target) || !launcherTapAt || Date.now() - launcherTapAt > 2600 || directInputTapAt >= launcherTapAt) return;
                event.target.blur();
                [0, 100, 350, 900, 1600].forEach(function(delay) { window.setTimeout(markLauncherOpen, delay); });
              }, true);
            })();
        """.trimIndent()

        private val MOBILE_CHAT_FOCUS_SCRIPT = """
            (function() {
              if (!/\/account\/chat\.php$/i.test(location.pathname)) return;
              if (window.__hamlogChatFocusGuardInstalled) return;
              window.__hamlogChatFocusGuardInstalled = true;
              var suppressUntil = 0;
              var lastRoomTapAt = 0;
              var lastComposerTapAt = 0;
              var roomNames = /^(?:skeds|global chat|глобальный чат|болтовня|rag chew)(?:\s*\d+\s*:?\s*)?$/i;
              var isEditable = function(element) {
                return !!element && element.matches('input:not([type="hidden"]):not([type="button"]):not([type="submit"]),textarea,[contenteditable="true"],[role="textbox"]');
              };
              var activeChatInput = function() {
                var active = document.activeElement;
                return isEditable(active) ? active : null;
              };
              var blurAutoFocusedInput = function() {
                if (Date.now() >= suppressUntil || lastComposerTapAt >= lastRoomTapAt) return;
                var active = activeChatInput();
                if (active) active.blur();
              };
              var markRoomSwitch = function(target) {
                if (!target || isEditable(target)) return false;
                var control = target.closest('a,button,[role="tab"],[role="button"],li');
                if (!control) return false;
                var label = (control.innerText || control.textContent || '').replace(/\s+/g, ' ').trim();
                if (!roomNames.test(label)) return false;
                lastRoomTapAt = Date.now();
                suppressUntil = lastRoomTapAt + 6000;
                [0, 120, 350, 800, 1500, 2600, 4200, 5600].forEach(function(delay) {
                  window.setTimeout(blurAutoFocusedInput, delay);
                });
                return true;
              };
              document.addEventListener('pointerdown', function(event) {
                if (isEditable(event.target)) {
                  lastComposerTapAt = Date.now();
                  suppressUntil = 0;
                  return;
                }
                markRoomSwitch(event.target);
              }, true);
              document.addEventListener('click', function(event) {
                markRoomSwitch(event.target);
              }, true);
              document.addEventListener('focusin', function(event) {
                if (!isEditable(event.target)) return;
                if (Date.now() < suppressUntil && lastComposerTapAt < lastRoomTapAt) {
                  window.setTimeout(blurAutoFocusedInput, 0);
                  window.setTimeout(blurAutoFocusedInput, 80);
                }
              }, true);
              var firstInput = activeChatInput();
              if (firstInput) firstInput.blur();
            })();
        """.trimIndent()

        private val MOBILE_CHAT_LANGUAGE_SCRIPT = """
            (function() {
              if (!/\/account\/chat\.php$/i.test(location.pathname)) return;
              var languageStyle = document.getElementById('hamlog-mobile-chat-language-style');
              if (!languageStyle) {
                languageStyle = document.createElement('style');
                languageStyle.id = 'hamlog-mobile-chat-language-style';
                document.head.appendChild(languageStyle);
              }
              languageStyle.textContent = `
                @media (max-width:600px) {
                  .hamlog-mobile-chat-language-wrap { flex:0 0 auto !important; width:auto !important; min-width:0 !important; max-width:76px !important; margin:0 0 0 auto !important; padding:0 !important; }
                  .hamlog-mobile-chat-language-control, .hamlog-mobile-chat-language-control * { display:inline-flex !important; flex:0 0 auto !important; align-items:center !important; justify-content:center !important; gap:4px !important; box-sizing:border-box !important; width:auto !important; min-width:0 !important; max-width:76px !important; min-height:0 !important; max-height:36px !important; margin:0 !important; padding:0 2px !important; font-size:14px !important; line-height:1.1 !important; white-space:nowrap !important; }
                  .hamlog-mobile-chat-language-control img, .hamlog-mobile-chat-language-control .flag-icon { width:16px !important; height:16px !important; max-width:16px !important; }
                  .chat-header-row { display:flex !important; flex-wrap:wrap !important; }
                  .chat-header-row > .chat-tabs-column { order:2 !important; flex:0 0 100% !important; width:100% !important; max-width:100% !important; }
                  .chat-header-row > .chat-controls-column { order:1 !important; display:flex !important; flex:0 0 100% !important; width:100% !important; max-width:100% !important; min-width:0 !important; flex-direction:row !important; flex-wrap:nowrap !important; align-items:center !important; justify-content:flex-start !important; gap:5px !important; margin:0 0 7px !important; padding:0 !important; }
                  .chat-translation-label { display:inline-block !important; flex:0 0 auto !important; margin:0 !important; font-size:11px !important; line-height:1.2 !important; white-space:nowrap !important; }
                  .hamlog-mobile-chat-russian-select { display:block !important; position:static !important; float:none !important; clear:none !important; transform:none !important; box-sizing:border-box !important; flex:0 1 96px !important; width:96px !important; min-width:0 !important; max-width:calc(100% - 78px) !important; min-height:34px !important; height:34px !important; max-height:34px !important; margin:0 !important; padding:3px 20px 3px 7px !important; font-size:12px !important; line-height:1.15 !important; white-space:nowrap !important; }
                  .hamlog-mobile-chat-mute { display:inline-flex !important; position:static !important; float:none !important; clear:none !important; transform:none !important; box-sizing:border-box !important; flex:0 0 34px !important; align-items:center !important; justify-content:center !important; width:34px !important; min-width:34px !important; max-width:34px !important; height:34px !important; min-height:34px !important; max-height:34px !important; margin:0 !important; padding:0 !important; font-size:11px !important; }
                  .hamlog-mobile-chat-room-tab { display:flex !important; position:static !important; float:none !important; transform:none !important; box-sizing:border-box !important; flex:1 1 0 !important; align-items:center !important; justify-content:center !important; min-width:0 !important; max-width:100% !important; min-height:48px !important; margin:0 !important; padding:7px 4px !important; font-size:14px !important; line-height:1.2 !important; text-align:center !important; white-space:nowrap !important; }
                }
              `;
              var compactLanguageControl = function() {
                var controls = Array.from(document.querySelectorAll('a,button,[role="button"]')).filter(function(element) {
                  return /^Русский(?:\s*[▼▾⌄])?$/i.test((element.innerText || element.textContent || '').replace(/\s+/g, ' ').trim());
                });
                controls.forEach(function(control) {
                  var wrapper = control.closest('li') || control.parentElement;
                  control.classList.add('hamlog-mobile-chat-language-control');
                  if (wrapper) wrapper.classList.add('hamlog-mobile-chat-language-wrap');
                  control.setAttribute('aria-label', 'Язык страницы: Русский');
                  control.setAttribute('title', 'Язык страницы: Русский');
                  control.style.setProperty('font-size', '15px', 'important');
                  control.style.setProperty('line-height', '1.1', 'important');
                  var walker = document.createTreeWalker(control, NodeFilter.SHOW_TEXT);
                  var textNodes = [];
                  while (walker.nextNode()) textNodes.push(walker.currentNode);
                  textNodes.forEach(function(node) {
                    if (/Русский/i.test(node.nodeValue || '')) node.nodeValue = node.nodeValue.replace(/Русский/ig, 'RU');
                  });
                });
                var translation = document.getElementById('translation');
                if (translation) {
                  translation.classList.add('hamlog-mobile-chat-russian-select');
                  translation.setAttribute('aria-label', 'Перевод сообщений чата');
                  Array.from(translation.options).forEach(function(option) {
                    if (option.value === 'ru') option.textContent = 'Русский';
                  });
                }
                var translationLabel = document.querySelector('.chat-translation-label');
                if (translationLabel) translationLabel.textContent = 'Перевод:';
                var muteButton = document.getElementById('mention-sound-toggle');
                if (muteButton) muteButton.classList.add('hamlog-mobile-chat-mute');
                Array.from(document.querySelectorAll('button,a,[role="button"]')).forEach(function(element) {
                  var iconText = Array.from(element.querySelectorAll('*')).map(function(child) {
                    return [child.id, child.className, child.getAttribute('title'), child.getAttribute('aria-label')].join(' ');
                  }).join(' ');
                  var metadata = [element.id, element.className, element.getAttribute('title'), element.getAttribute('aria-label'), iconText].join(' ');
                  var label = (element.innerText || element.textContent || '').replace(/\s+/g, ' ').trim();
                  if (/^(?:skeds|global chat|глобальный чат|болтовня|rag chew)(?:\s*\d+\s*:?\s*)?$/i.test(label)) {
                    element.classList.add('hamlog-mobile-chat-room-tab');
                    element.style.setProperty('font-size', '14px', 'important');
                    element.style.setProperty('line-height', '1.2', 'important');
                    element.style.setProperty('white-space', 'nowrap', 'important');
                  }
                });
              };
              compactLanguageControl();
              window.setTimeout(compactLanguageControl, 300);
              window.setTimeout(compactLanguageControl, 1000);
            })();
        """.trimIndent()

        private val MOBILE_SCROLL_POSITION_SCRIPT = """
            (function() {
              if (window.__hamlogScrollPositionInstalled) return;
              window.__hamlogScrollPositionInstalled = true;
              var pageIdentity = location.pathname + location.search;
              if (/\/account\/inboundqsl\.php$/i.test(location.pathname)) {
                var listHeading = Array.from(document.querySelectorAll('h1,h2,h3'))
                  .map(function(element) { return (element.innerText || element.textContent || '').replace(/\s+/g, ' ').trim(); })
                  .find(function(text) { return /^HQSL\s*\/\s*[A-Z0-9/]+/i.test(text); });
                pageIdentity = location.pathname + ':' + (listHeading || 'HQSL').toUpperCase();
              }
              var key = 'hamlog-mobile-scroll:v3:' + pageIdentity;
              var userMoved = false;
              var restoreFinished = false;
              try {
                var storage = window.sessionStorage;
                var getScrollElement = function() {
                  var candidates = [document.body, document.documentElement, document.scrollingElement]
                    .filter(function(element, index, all) { return element && all.indexOf(element) === index; });
                  candidates.sort(function(left, right) {
                    return (right.scrollHeight - right.clientHeight) - (left.scrollHeight - left.clientHeight);
                  });
                  return candidates[0] || document.scrollingElement || document.documentElement;
                };
                var initialPosition = Math.max(0, Number(storage.getItem(key) || 0));
                var savePositionNow = function() {
                  var scroller = getScrollElement();
                  try { storage.setItem(key, String(Math.max(0, scroller.scrollTop || 0))); } catch (_) {}
                };
                var saveQueued = false;
                var savePosition = function() {
                  if (saveQueued) return;
                  saveQueued = true;
                  window.requestAnimationFrame(function() { savePositionNow(); saveQueued = false; });
                };
                var markUserMove = function() { userMoved = true; };
                window.addEventListener('scroll', savePosition, {passive:true});
                document.addEventListener('scroll', savePosition, {passive:true,capture:true});
                document.addEventListener('pagehide', savePositionNow, true);
                window.addEventListener('pagehide', savePosition);
                window.addEventListener('beforeunload', savePositionNow);
                window.addEventListener('touchmove', markUserMove, {passive:true, once:true});
                window.addEventListener('wheel', markUserMove, {passive:true, once:true});
                window.addEventListener('keydown', function(event) {
                  if (/^(ArrowDown|ArrowUp|PageDown|PageUp|Home|End| )$/.test(event.key)) markUserMove();
                }, {once:true});
                if (initialPosition > 0) {
                  var attempts = 0;
                  var restorePosition = function() {
                    var scroller = getScrollElement();
                    if (restoreFinished || userMoved || scroller.scrollTop > 0) { restoreFinished = true; return; }
                    var maxPosition = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
                    if (maxPosition >= initialPosition || attempts >= 30) {
                      scroller.scrollTop = Math.min(initialPosition, maxPosition);
                      restoreFinished = true;
                    } else {
                      attempts += 1;
                      window.setTimeout(restorePosition, 100);
                    }
                  };
                  window.requestAnimationFrame(function() { window.setTimeout(restorePosition, 100); });
                }
              } catch (_) {}
            })();
        """.trimIndent()

        private val MOBILE_CALLS_TAB_STATE_SCRIPT = """
            (function() {
              var path = location.pathname.toLowerCase();
              if (path !== '/account/calls.php') return;
              var stateKey = 'hamlog-mobile-calls-tab:v1';
              var storage;
              try { storage = window.localStorage; } catch (_) { return; }
              var userSelected = false;
              var restoring = false;
              var attempts = 0;
              var targetTabId = '';
              try { targetTabId = storage.getItem(stateKey) || ''; } catch (_) {}
              var validTabId = function(value) {
                return value === 'current-tab-md' || value === 'pasted-tab-md';
              };
              if (!validTabId(targetTabId)) targetTabId = '';
              document.addEventListener('click', function(event) {
                var tab = event.target && event.target.closest ? event.target.closest('#current-tab-md,#pasted-tab-md') : null;
                if (!tab) return;
                userSelected = true;
                targetTabId = tab.id;
                try { storage.setItem(stateKey, targetTabId); } catch (_) {}
              }, true);
              var restoreSelectedTab = function() {
                if (userSelected || !validTabId(targetTabId) || restoring) return;
                var target = document.getElementById(targetTabId);
                if (!target) {
                  attempts += 1;
                  if (attempts < 30) window.setTimeout(restoreSelectedTab, 100);
                  return;
                }
                var selected = document.querySelector('#tabs [aria-selected="true"]');
                if (selected && selected.id === targetTabId) return;
                restoring = true;
                target.click();
                window.setTimeout(function() { restoring = false; }, 80);
                attempts += 1;
                if (attempts < 12) window.setTimeout(restoreSelectedTab, 250);
              };
              [0, 100, 300, 700, 1400, 2400].forEach(function(delay) {
                window.setTimeout(restoreSelectedTab, delay);
              });
              var tabs = document.getElementById('tabs');
              if (tabs && !tabs.hamlogStateObserver) {
                tabs.hamlogStateObserver = new MutationObserver(function() {
                  if (userSelected || restoring || !validTabId(targetTabId)) return;
                  window.setTimeout(restoreSelectedTab, 0);
                });
                tabs.hamlogStateObserver.observe(tabs, {subtree:true,childList:true,attributes:true,attributeFilter:['class','aria-selected']});
              }
            })();
        """.trimIndent()

        private val MOBILE_PAGE_FIXES_SCRIPT = """
            (function() {
              var path = location.pathname.toLowerCase();
              if (path.endsWith('/account/dxcc.php') || path.endsWith('/account/waz.php')) {
                var applyMatrix = function() {
                  document.querySelectorAll('table.dxcc-matrix').forEach(function(table) {
                    var wrap = table.closest('.dxcc-matrix-scroll') || table.parentElement;
                    if (!wrap) return;
                    wrap.classList.add('dxcc-matrix-scroll');
                    wrap.setAttribute('role','region');
                    wrap.setAttribute('aria-label','Таблица статистики по диапазонам и видам связи');
                    wrap.setAttribute('tabindex','0');
                    if (!wrap.previousElementSibling || !wrap.previousElementSibling.classList.contains('hamlog-matrix-scroll-hint')) {
                      var hint = document.createElement('div');
                      hint.className = 'hamlog-matrix-scroll-hint';
                      hint.textContent = 'Листайте таблицу вправо, чтобы увидеть остальные диапазоны и виды связи.';
                      wrap.parentElement.insertBefore(hint,wrap);
                    }
                    table.querySelectorAll('tbody td').forEach(function(cell) {
                      var mark = cell.querySelector('.dxcc-mark');
                      if (mark) {
                        var value = (mark.innerText || mark.textContent || '').trim().toUpperCase();
                        mark.classList.toggle('hamlog-matrix-confirmed',value === 'C');
                        mark.classList.toggle('hamlog-matrix-worked',value === 'W');
                      } else if (!(cell.innerText || cell.textContent || '').replace(/[\s\u00a0]/g,'')) cell.classList.add('hamlog-matrix-empty');
                    });
                  });
                  if (path.endsWith('/account/waz.php')) {
                    var map = {'statistics of waz (cq zones)':'Статистика WAZ (зоны CQ)','cq zones by band and mode':'Зоны CQ по диапазонам и видам связи','waz awards and plaques':'Дипломы и плакетки WAZ'};
                    var walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT),nodes=[],node;
                    while((node=walker.nextNode()))nodes.push(node);
                    nodes.forEach(function(n){Object.keys(map).forEach(function(key){var text=n.nodeValue||'',index=text.toLowerCase().indexOf(key);if(index>=0)n.nodeValue=text.slice(0,index)+map[key]+text.slice(index+key.length);});});
                  }
                };
                applyMatrix(); window.setTimeout(applyMatrix,500); window.setTimeout(applyMatrix,1400);
              }
              if (path.endsWith('/account/settings.php')) {
                var input=document.querySelector('input[name="wwpass_comment"]'), table=input && input.closest('table');
                if (table) {
                  table.classList.add('settings-wwpass-table');
                  if (table.parentElement) table.parentElement.classList.add('settings-wwpass-mobile-wrap');
                  var labels=Array.from(table.querySelectorAll('thead th,thead td')).map(function(c){return (c.innerText || c.textContent || '').replace(/\s+/g,' ').trim();});
                  table.querySelectorAll('tbody tr').forEach(function(row){Array.from(row.cells).forEach(function(cell,i){if(labels[i])cell.setAttribute('data-label',labels[i]);});});
                }
                var sessionTable=Array.from(document.querySelectorAll('table')).find(function(candidate) {
                  var text=(candidate.innerText || candidate.textContent || '').toLowerCase();
                  return text.indexOf('browser / device')>=0 && text.indexOf('login method')>=0;
                });
                if (sessionTable) {
                  var sessionWrap=sessionTable.parentElement;
                  if (sessionWrap) {
                    sessionWrap.classList.add('hamlog-mobile-table-scroll');
                    sessionWrap.setAttribute('role','region');
                    sessionWrap.setAttribute('aria-label','Список активных сеансов. Прокручивайте таблицу по горизонтали.');
                    sessionWrap.setAttribute('tabindex','0');
                    sessionTable.classList.add('hamlog-mobile-wide-table');
                    if (!sessionWrap.previousElementSibling || !sessionWrap.previousElementSibling.classList.contains('hamlog-mobile-table-hint')) {
                      var sessionHint=document.createElement('div');
                      sessionHint.className='hamlog-mobile-table-hint';
                      sessionHint.textContent='Проведите по таблице в сторону, чтобы увидеть все данные сеансов.';
                      sessionWrap.parentElement.insertBefore(sessionHint,sessionWrap);
                    }
                  }
                }
              }
              if (path.endsWith('/account/teams.php')) {
                document.querySelectorAll('table').forEach(function(table) {
                  if (!table.tBodies || !table.tBodies.length || table.rows.length < 2) return;
                  var wrap=table.parentElement;
                  if (!wrap) return;
                  wrap.classList.add('hamlog-mobile-team-table-scroll');
                  wrap.setAttribute('role','region');
                  wrap.setAttribute('aria-label','Таблица команды. Прокручивайте по горизонтали, чтобы увидеть все действия.');
                  wrap.setAttribute('tabindex','0');
                  table.classList.add('hamlog-mobile-wide-table');
                  if (!wrap.previousElementSibling || !wrap.previousElementSibling.classList.contains('hamlog-mobile-team-table-hint')) {
                    var hint=document.createElement('div');
                    hint.className='hamlog-mobile-team-table-hint';
                    hint.textContent='Проведите по таблице в сторону, чтобы увидеть действия и журналы.';
                    wrap.parentElement.insertBefore(hint,wrap);
                  }
                });
              }
              if (path.endsWith('/account/support.php')) {
                var form=document.getElementById('support-form'), message=document.getElementById('support-message');
                if (message && !message.dataset.hamlogFocusAssist) {
                  message.dataset.hamlogFocusAssist='1';
                  message.addEventListener('focus',function(){window.setTimeout(function(){message.scrollIntoView({block:'center',behavior:'smooth'});},350);});
                }
                if (form) {
                  var replacements={'Contact support':'Связаться с поддержкой','Subject':'Тема','Images':'Вложения','Attach screenshots or other files (optional).':'При необходимости приложите скриншоты или другие файлы.','SEND TO SUPPORT':'Отправить в поддержку'};
                  var walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT), nodes=[],node;
                  while((node=walker.nextNode()))nodes.push(node);
                  nodes.forEach(function(n){var value=(n.nodeValue||'').trim(),lower=value.toLowerCase();if(replacements[value])n.nodeValue=n.nodeValue.replace(value,replacements[value]);else if(lower.indexOf('up to 3 images')===0)n.nodeValue=n.nodeValue.replace(value,'До 3 изображений, до 5 МБ каждое. Форматы JPEG, PNG или GIF.');else if(lower==='send to support')n.nodeValue=n.nodeValue.replace(value,'Отправить в поддержку');});
                  var submit=form.querySelector('button[type=submit],input[type=submit]');if(submit)submit.classList.add('support-submit');
                }
              }
              if (path.endsWith('/account/api.php')) {
                var map={'Applications':'Приложения','No applications registered yet. Register your application to get a client ID and secret.':'Приложения ещё не зарегистрированы. Регистрация выдаёт идентификатор клиента и секрет для входа через HAMLOG.','OpenID Connect configuration':'Настройки OpenID Connect','Issuer URL':'Адрес издателя','Discovery URL':'Адрес конфигурации','Authorization endpoint':'Адрес авторизации','Token endpoint':'Адрес выдачи токена','UserInfo endpoint':'Адрес профиля пользователя','JWKS endpoint':'Адрес открытых ключей','Register your application':'Зарегистрировать приложение','Copy Issuer URL':'Копировать адрес издателя','Copy Discovery URL':'Копировать адрес конфигурации','Scopes and claims':'Области доступа и данные профиля','Scope':'Область доступа','Returned claims':'Возвращаемые данные','Code examples':'Примеры кода','Choose a language for a server-side sign-in example.':'Выберите язык для серверного примера входа.','Lists':'Списки','MCP server':'Сервер MCP','HAMLOG MCP server':'MCP-сервер HAMLOG'};
                var root=document.querySelector('main')||document.body,walker=document.createTreeWalker(root,NodeFilter.SHOW_TEXT),nodes=[],node;
                while((node=walker.nextNode()))nodes.push(node);
                nodes.forEach(function(n){var value=(n.nodeValue||'').trim();if(map[value])n.nodeValue=n.nodeValue.replace(value,map[value]);});
              }
            })();
        """.trimIndent()

        private val MOBILE_LAYOUT_SCRIPT = """
            (function() {
              if (!document.head) return;
              var viewport = document.querySelector('meta[name="viewport"]');
              if (!viewport) {
                viewport = document.createElement('meta');
                viewport.name = 'viewport';
                document.head.appendChild(viewport);
              }
              viewport.content = 'width=device-width, initial-scale=1, minimum-scale=0.5, maximum-scale=5, user-scalable=yes';
              var css = document.getElementById('hamlog-android-mobile-layout');
              if (!css) {
                css = document.createElement('style');
                css.id = 'hamlog-android-mobile-layout';
                document.head.appendChild(css);
              }
                css.textContent = `
                *, *::before, *::after { box-sizing:border-box !important; }
                html, body { min-width:0 !important; width:100% !important; max-width:100% !important; overflow-x:hidden !important; }
                a.button-collapse, .button-collapse, .navbar-toggler, .navbar-toggle,
                .sidenav-trigger { display:none !important; }
                body { overflow-wrap:anywhere; }
                img, video, canvas, svg { max-width:100% !important; height:auto; }
                iframe { width:100% !important; max-width:100% !important; }
                .container, .container-fluid, .row, [class*="col-"] { min-width:0 !important; max-width:100% !important; }
                .row { margin-left:0 !important; margin-right:0 !important; }
                nav, .navbar, .navbar .container, .navbar .container-fluid, .navbar-nav, .navbar-collapse { min-width:0 !important; max-width:100% !important; }
                main { margin-top:0 !important; padding-top:8px !important; }
                .table-responsive, .dataTables_wrapper, .dataTables_scroll,
                .table-wrap, .table-container { width:100% !important; min-width:0 !important; max-width:100% !important; overflow-x:auto !important; }
                .dataTables_wrapper table { width:100% !important; max-width:100% !important; }
                .nav-tabs, .nav-pills { display:flex !important; flex-wrap:wrap !important; max-width:100% !important; }
                .nav-tabs > li, .nav-pills > li { flex:1 1 45%; text-align:center; }
                .nav-tabs .nav-link, .nav-pills .nav-link { white-space:normal !important; }
                input, select, textarea, button, .btn { min-width:0 !important; max-width:100% !important; }
                @media (max-width: 600px) {
                  .container, .container-fluid { width:100% !important; padding-left:10px !important; padding-right:10px !important; }
                  .dxcc-matrix-scroll { display:block !important; width:100% !important; min-width:0 !important; max-width:100% !important; overflow-x:auto !important; overflow-y:hidden !important; overscroll-behavior-x:contain !important; -webkit-overflow-scrolling:touch !important; scrollbar-width:auto !important; scrollbar-color:#007a78 #dce8e9 !important; border:1px solid #c9d9dc !important; border-radius:12px !important; background:#fff !important; }
                  .dxcc-matrix-scroll::-webkit-scrollbar { height:10px !important; }
                  .dxcc-matrix-scroll::-webkit-scrollbar-track { background:#e5edef !important; border-radius:8px !important; }
                  .dxcc-matrix-scroll::-webkit-scrollbar-thumb { background:#007a78 !important; border:2px solid #e5edef !important; border-radius:8px !important; }
                  .dxcc-matrix { width:max-content !important; min-width:max-content !important; max-width:none !important; table-layout:fixed !important; margin:0 !important; }
                  .dxcc-matrix colgroup col:not(:first-child) { width:max(40px,calc(40px * var(--hamlog-text-zoom,1))) !important; }
                  .dxcc-matrix th:first-child, .dxcc-matrix td:first-child { position:sticky !important; left:0 !important; z-index:2 !important; width:220px !important; min-width:220px !important; max-width:220px !important; background:#fff !important; box-shadow:3px 0 6px rgba(26,54,63,.12) !important; }
                  .dxcc-matrix thead th:first-child { z-index:4 !important; background:#e3f1f0 !important; }
                  .dxcc-matrix thead tr:first-child th[colspan] { height:38px !important; min-height:38px !important; padding:7px 3px !important; background:#dceeed !important; color:#25464d !important; font-size:12px !important; line-height:1.2 !important; font-weight:800 !important; text-align:center !important; border-bottom:2px solid #b8d0d3 !important; }
                  .dxcc-matrix thead tr:nth-child(2) th { height:36px !important; min-height:36px !important; padding:6px 2px !important; background:#edf5f5 !important; font-size:11px !important; line-height:1.15 !important; font-weight:800 !important; text-align:center !important; }
                  .dxcc-matrix thead th[scope=colgroup] { border-left:2px solid #b8d0d3 !important; }
                  .dxcc-matrix tbody td:nth-child(2), .dxcc-matrix tbody td:nth-child(5), .dxcc-matrix tbody td:nth-child(8), .dxcc-matrix tbody td:nth-child(11), .dxcc-matrix tbody td:nth-child(13), .dxcc-matrix tbody td:nth-child(16), .dxcc-matrix tbody td:nth-child(19), .dxcc-matrix tbody td:nth-child(22), .dxcc-matrix tbody td:nth-child(25) { border-left:2px solid #b8d0d3 !important; }
                  .dxcc-matrix thead th:not(:first-child), .dxcc-matrix tbody td:not(:first-child) { width:max(40px,calc(40px * var(--hamlog-text-zoom,1))) !important; min-width:max(40px,calc(40px * var(--hamlog-text-zoom,1))) !important; max-width:max(40px,calc(40px * var(--hamlog-text-zoom,1))) !important; padding:5px 2px !important; text-align:center !important; vertical-align:middle !important; white-space:nowrap !important; }
                  .dxcc-matrix tbody tr:nth-child(even) td:first-child { background:#f7f9fa !important; }
                  .dxcc-matrix tbody td.hamlog-matrix-empty { background:#f2f5f6 !important; }
                  .dxcc-matrix tbody tr:nth-child(even) td.hamlog-matrix-empty { background:#eaf0f1 !important; }
                  .dxcc-matrix .dxcc-mark { display:inline-flex !important; align-items:center !important; justify-content:center !important; width:max(24px,calc(24px * var(--hamlog-text-zoom,1))) !important; min-width:max(24px,calc(24px * var(--hamlog-text-zoom,1))) !important; height:max(24px,calc(24px * var(--hamlog-text-zoom,1))) !important; min-height:max(24px,calc(24px * var(--hamlog-text-zoom,1))) !important; margin:0 auto !important; border-radius:7px !important; font-size:13px !important; line-height:1 !important; font-weight:800 !important; text-decoration:none !important; opacity:1 !important; }
                  .dxcc-matrix .dxcc-mark.hamlog-matrix-confirmed { background:#007a78 !important; color:#fff !important; }
                  .dxcc-matrix .dxcc-mark.hamlog-matrix-worked { background:#e7ad24 !important; color:#302400 !important; }
                  .hamlog-matrix-scroll-hint { display:flex !important; align-items:center !important; gap:8px !important; width:100% !important; margin:8px 0 10px !important; padding:9px 12px !important; border:1px solid #c9d9dc !important; border-radius:10px !important; background:#eff6f6 !important; color:#36545d !important; font-size:13px !important; line-height:1.35 !important; }
                  .settings-wwpass-mobile-wrap { width:100% !important; min-width:0 !important; max-width:100% !important; overflow:visible !important; }
                  .hamlog-mobile-table-scroll, .hamlog-mobile-team-table-scroll { display:block !important; box-sizing:border-box !important; width:100% !important; min-width:0 !important; max-width:100% !important; overflow-x:auto !important; overflow-y:hidden !important; overscroll-behavior-x:contain !important; -webkit-overflow-scrolling:touch !important; scrollbar-width:auto !important; scrollbar-color:#007a78 #dce8e9 !important; border:1px solid #c9d9dc !important; border-radius:10px !important; }
                  .hamlog-mobile-table-scroll::-webkit-scrollbar, .hamlog-mobile-team-table-scroll::-webkit-scrollbar { height:9px !important; }
                  .hamlog-mobile-table-scroll::-webkit-scrollbar-track, .hamlog-mobile-team-table-scroll::-webkit-scrollbar-track { background:#e5edef !important; }
                  .hamlog-mobile-table-scroll::-webkit-scrollbar-thumb, .hamlog-mobile-team-table-scroll::-webkit-scrollbar-thumb { background:#007a78 !important; border:2px solid #e5edef !important; border-radius:8px !important; }
                  .hamlog-mobile-wide-table { width:max-content !important; min-width:760px !important; max-width:none !important; table-layout:auto !important; }
                  .hamlog-mobile-table-hint, .hamlog-mobile-team-table-hint { width:100% !important; box-sizing:border-box !important; margin:8px 0 !important; padding:9px 12px !important; border:1px solid #c9d9dc !important; border-radius:10px !important; background:#eff6f6 !important; color:#36545d !important; font-size:13px !important; line-height:1.35 !important; }
                  .settings-wwpass-table { display:block !important; width:100% !important; min-width:0 !important; max-width:100% !important; border-collapse:separate !important; border-spacing:0 !important; }
                  .settings-wwpass-table thead { display:none !important; }
                  .settings-wwpass-table tbody { display:block !important; width:100% !important; }
                  .settings-wwpass-table tbody tr { display:grid !important; grid-template-columns:repeat(2,minmax(0,1fr)) !important; gap:8px 10px !important; width:100% !important; margin:0 0 12px !important; padding:12px !important; border:1px solid #d3e0e3 !important; border-radius:13px !important; background:#fff !important; box-shadow:0 2px 6px rgba(20,52,62,.08) !important; }
                  .settings-wwpass-table tbody tr > * { display:block !important; width:auto !important; min-width:0 !important; max-width:100% !important; padding:5px 3px !important; border:0 !important; overflow-wrap:anywhere !important; }
                  .settings-wwpass-table tbody tr > :nth-child(3), .settings-wwpass-table tbody tr > :nth-child(4) { grid-column:1 / -1 !important; }
                  html.hamlog-mobile-large-text .settings-wwpass-table tbody tr { grid-template-columns:minmax(0,1fr) !important; }
                  html.hamlog-mobile-large-text .settings-wwpass-table tbody tr > * { grid-column:1 / -1 !important; white-space:normal !important; overflow-wrap:anywhere !important; }
                  .settings-wwpass-table tbody tr > :last-child:empty { display:none !important; }
                  .settings-wwpass-table td[data-label]::before, .settings-wwpass-table th[data-label]::before { display:block !important; margin:0 0 4px !important; color:#637984 !important; font-size:11px !important; line-height:1.2 !important; font-weight:700 !important; }
                  .settings-wwpass-table td[data-label]::before, .settings-wwpass-table th[data-label]::before { content:attr(data-label) !important; }
                  .settings-wwpass-table .settings-key-comment { width:100% !important; min-width:0 !important; }
                  .settings-wwpass-table .settings-key-comment input[type=text] { display:block !important; width:100% !important; min-width:0 !important; min-height:44px !important; margin:0 !important; }
                  #support-form { width:100% !important; max-width:100% !important; min-width:0 !important; }
                  #support-form input:not([type=file]):not([type=hidden]), #support-form textarea { width:100% !important; min-width:0 !important; max-width:100% !important; }
                  #support-form textarea { height:180px !important; min-height:180px !important; max-height:40vh !important; resize:vertical !important; scroll-margin-top:90px !important; scroll-margin-bottom:90px !important; }
                  #support-form .support-submit { display:block !important; width:100% !important; min-height:48px !important; margin:12px 0 0 !important; white-space:normal !important; }
                  .navbar, .navbar .container, .navbar .container-fluid { width:100% !important; flex-wrap:wrap !important; }
                  .navbar-nav, .navbar-collapse { display:flex !important; flex-wrap:wrap !important; width:100% !important; }
                  .navbar-fixed-top, .navbar.fixed-top, .fixed-top { position:relative !important; }
                  main { margin-top:0 !important; padding-top:8px !important; }
                  main .jumbotron { margin-bottom:8px !important; }
                  body .row > * { flex:0 0 100% !important; width:100% !important; max-width:100% !important; min-width:0 !important; }
                  .row > [class*="col-"] { flex:0 0 100% !important; width:100% !important; max-width:100% !important; padding-left:4px !important; padding-right:4px !important; }
                  .d-flex { flex-wrap:wrap !important; }
                  .d-flex > .flex-fill { flex:1 1 100% !important; width:100% !important; min-width:0 !important; }
                  .card, .card-body, .form-group, .input-group { min-width:0 !important; max-width:100% !important; }
                  .form-control, .form-select, input:not([type=checkbox]):not([type=radio]):not([type=hidden]), select, textarea { width:100% !important; }
                  table { max-width:100% !important; }
                  .modal { position:fixed !important; inset:0 !important; width:100vw !important; height:100vh !important; max-width:100vw !important; overflow-x:hidden !important; overflow-y:auto !important; padding:max(8px,env(safe-area-inset-top)) 10px max(8px,env(safe-area-inset-bottom)) !important; }
                  .modal.show { display:flex !important; align-items:center !important; justify-content:center !important; }
                  .modal.show .modal-dialog { display:flex !important; align-items:stretch !important; width:100% !important; max-width:520px !important; min-width:0 !important; max-height:100% !important; margin:0 auto !important; transform:none !important; transition:none !important; }
                  .modal.show .modal-dialog.contest-settings-dialog { height:calc(100vh - 24px) !important; height:calc(100dvh - 24px) !important; }
                  .modal.show .modal-content { display:flex !important; flex-direction:column !important; width:100% !important; min-width:0 !important; max-height:calc(100vh - 24px) !important; max-height:calc(100dvh - 24px) !important; overflow:hidden !important; }
                  .modal.show .modal-dialog.contest-settings-dialog .modal-content { height:100% !important; min-height:0 !important; }
                  .modal.show.hamlog-contest-settings-modal { display:flex !important; align-items:stretch !important; justify-content:center !important; overflow:hidden !important; touch-action:pan-y !important; }
                  .modal.show.hamlog-contest-settings-modal .modal-dialog { display:flex !important; flex:1 1 auto !important; height:calc(100vh - 24px) !important; height:calc(100dvh - 24px) !important; max-height:calc(100vh - 24px) !important; max-height:calc(100dvh - 24px) !important; min-height:0 !important; }
                  .modal.show.hamlog-contest-settings-modal .modal-content { display:flex !important; flex:1 1 auto !important; flex-direction:column !important; height:100% !important; min-height:0 !important; max-height:100% !important; overflow:hidden !important; }
                  .modal.show .modal-header, .modal.show .modal-footer { flex:0 0 auto !important; flex-wrap:wrap !important; }
                  .modal.show .modal-header { align-items:flex-start !important; gap:4px !important; }
                  .modal.show .modal-title { min-width:0 !important; max-width:100% !important; overflow-wrap:anywhere !important; }
                  .modal.show .modal-body { flex:1 1 auto !important; min-height:0 !important; max-height:none !important; overflow-x:hidden !important; overflow-y:auto !important; overscroll-behavior:contain !important; -webkit-overflow-scrolling:touch !important; }
                  .modal.show .modal-dialog.contest-settings-dialog .modal-body { flex:1 1 0 !important; height:auto !important; min-height:0 !important; max-height:none !important; overflow-y:auto !important; }
                  .modal.show.hamlog-contest-settings-modal .modal-body { display:block !important; flex:1 1 0 !important; height:0 !important; min-height:0 !important; max-height:none !important; overflow-x:hidden !important; overflow-y:scroll !important; overscroll-behavior:contain !important; -webkit-overflow-scrolling:touch !important; touch-action:pan-y !important; }
                  .modal.show button, .modal.show .btn { min-height:44px !important; white-space:normal !important; }
                  .modal-backdrop { position:fixed !important; inset:0 !important; }
                  #tabs.nav-tabs.md-tabs { display:flex !important; flex-flow:row nowrap !important; align-items:stretch !important; width:100% !important; min-width:0 !important; max-width:100% !important; margin:0 0 12px !important; padding:0 !important; overflow:visible !important; }
                  #tabs.nav-tabs.md-tabs > li.nav-item { display:flex !important; flex:1 1 0 !important; width:50% !important; min-width:0 !important; max-width:50% !important; margin:0 !important; overflow:hidden !important; }
                  #tabs.nav-tabs.md-tabs > li.nav-item > a.nav-link { display:flex !important; flex:1 1 auto !important; align-items:center !important; justify-content:center !important; width:100% !important; min-width:0 !important; min-height:48px !important; margin:0 !important; padding:8px 5px !important; font-size:14px !important; line-height:1.2 !important; text-align:center !important; white-space:normal !important; overflow-wrap:anywhere !important; }
                  #tabcontent.tab-content { margin:0 !important; padding:12px !important; }
                  .view.cover { height:auto !important; min-height:0 !important; max-height:none !important; overflow:visible !important; }
                  .view.cover > .container.h-75 { height:auto !important; min-height:0 !important; max-height:none !important; padding-top:.5rem !important; }
                  .view.cover .row.h-100 { height:auto !important; min-height:0 !important; padding-top:0 !important; }
                  header img.logo, .view.cover img.logo { width:72px !important; max-width:72px !important; height:auto !important; }
                  .view.cover svg { width:100% !important; max-width:100% !important; height:auto !important; }
                  .view.cover .row { margin-left:0 !important; margin-right:0 !important; }
                  .wow { visibility:visible !important; opacity:1 !important; transform:none !important; animation:none !important; }
                  .dataTables_wrapper .dataTables_paginate ul.pagination { display:flex; flex-wrap:wrap; justify-content:center; }
                  .dataTables_wrapper .dataTables_filter input { width:min(58vw, 280px); }
                  .dashboard-activity-section, .dashboard-awards-section,
                  .dashboard-activity-list, .dashboard-awards-list {
                    width:100% !important; max-width:100% !important; min-width:0 !important;
                  }
                  #draginputs { display:block !important; width:100% !important; min-width:0 !important; max-width:100% !important; table-layout:fixed !important; }
                  #draginputs > tbody { display:block !important; width:100% !important; max-width:100% !important; }
                  #draginputs > tbody > tr { display:grid !important; grid-template-columns:minmax(0,1fr) !important; gap:8px !important; width:100% !important; max-width:100% !important; }
                  #draginputs > tbody > tr > td { display:block !important; width:auto !important; min-width:0 !important; max-width:100% !important; padding:4px !important; white-space:normal !important; }
                  #draginputs td input, #draginputs td select, #draginputs td textarea { width:100% !important; min-width:0 !important; max-width:100% !important; }
                  body:has(#contest) #contest { width:100% !important; min-height:44px !important; border-radius:10px !important; }
                  body:has(#contest) #contestsettingsbutton, body:has(#contest) #contestDefaultView { min-height:44px !important; white-space:normal !important; line-height:1.2 !important; padding:8px 10px !important; }
                  body:has(#contest) #contest-select-arrow { display:none !important; }
                  html:has(#contest), body:has(#contest) { height:auto !important; min-height:100% !important; max-height:none !important; overflow-x:hidden !important; overflow-y:auto !important; }
                  body:has(#contest) main { height:auto !important; min-height:0 !important; max-height:none !important; overflow:visible !important; }
                  body:has(#contest) #contest-settings-arrow { display:none !important; }
                  body:has(#contest) #contest-settings-notice.hamlog-mobile-contest-settings-notice { position:static !important; inset:auto !important; transform:none !important; width:calc(100% - 20px) !important; max-width:520px !important; margin:10px auto !important; z-index:auto !important; }
                  body:has(#contest) .contest-lastqso-wrap, body:has(#contest) #lastqso, body:has(#contest) #qsos { height:auto !important; min-height:0 !important; max-height:none !important; }
                  body:has(#contest) .hamlog-contest-log-scroll { display:block !important; width:100% !important; min-width:0 !important; max-width:100% !important; overflow-x:auto !important; overflow-y:hidden !important; overscroll-behavior-x:contain !important; -webkit-overflow-scrolling:touch !important; scrollbar-width:auto !important; scrollbar-color:#007a78 #dce8e9 !important; border:1px solid #c9d9dc !important; border-radius:12px !important; background:#fff !important; }
                  body:has(#contest) .hamlog-contest-log-scroll::-webkit-scrollbar { height:9px !important; }
                  body:has(#contest) .hamlog-contest-log-scroll::-webkit-scrollbar-track { background:#e5edef !important; border-radius:8px !important; }
                  body:has(#contest) .hamlog-contest-log-scroll::-webkit-scrollbar-thumb { background:#007a78 !important; border:2px solid #e5edef !important; border-radius:8px !important; }
                  body:has(#contest) .hamlog-contest-scroll-hint { display:block !important; width:100% !important; margin:8px 0 !important; padding:9px 12px !important; border:1px solid #c9d9dc !important; border-radius:10px !important; background:#eff6f6 !important; color:#36545d !important; font-size:13px !important; line-height:1.35 !important; }
                  body:has(#contest) #qsos { width:max-content !important; min-width:850px !important; max-width:none !important; table-layout:auto !important; margin:0 !important; }
                  body:has(#contest) #qsos th, body:has(#contest) #qsos td { min-width:58px !important; max-width:none !important; padding:6px 7px !important; white-space:nowrap !important; vertical-align:middle !important; }
                  body:has(#contest) #qsos .qso-field-seq { min-width:54px !important; }
                  body:has(#contest) #qsos .qso-field-time { min-width:82px !important; }
                  body:has(#contest) #qsos .qso-field-cals { min-width:120px !important; }
                  body:has(#contest) #qsos .qso-field-band { min-width:62px !important; }
                  body:has(#contest) #qsos .qso-field-frequency { min-width:82px !important; }
                  body:has(#contest) #qsos .qso-field-mode { min-width:72px !important; }
                  body:has(#contest) #qsos .qso-field-rsts, body:has(#contest) #qsos .qso-field-rstr { min-width:76px !important; }
                  body:has(#contest) #qsos .qso-field-prefecture, body:has(#contest) #qsos .qso-field-zone { min-width:92px !important; }
                  body:has(#contest) #qsos .qso-field-actions { min-width:90px !important; }
                  body:has(#contest) #qsos thead input, body:has(#contest) #qsos thead select { width:100% !important; min-width:64px !important; max-width:132px !important; height:34px !important; margin:0 !important; padding:4px 6px !important; font-size:12px !important; line-height:1.2 !important; }
                  body.contest-awaiting-selection .contest-lastqso-wrap, body.contest-awaiting-selection #contest-entry-wrap,
                  body.contest-awaiting-selection #contest-select-notice { display:none !important; }
                  body:has(#contest) .hamlog-contest-empty-lastqso { display:none !important; }
                  body.contest-awaiting-selection main > .jumbotron { display:none !important; }
                  body.contest-awaiting-selection .hamlog-contest-empty-state { display:flex !important; }
                  .hamlog-contest-empty-state { display:none; align-items:flex-start; gap:12px; width:calc(100% - 20px); max-width:560px; margin:16px auto !important; padding:16px !important; border:1px solid #c9dfe3; border-radius:16px; background:#fff; color:#25444f; box-shadow:0 3px 12px rgba(23,61,73,.09); }
                  .hamlog-contest-empty-state .hamlog-contest-empty-icon { flex:0 0 40px; width:40px; height:40px; display:flex; align-items:center; justify-content:center; border-radius:12px; background:#e7f5f4; color:#007476; font-size:21px; font-weight:700; }
                  .hamlog-contest-empty-state strong { display:block; margin:0 0 4px; font-size:16px; line-height:1.3; }
                  .hamlog-contest-empty-state span { display:block; font-size:14px; line-height:1.4; color:#5a707b; }
                  body:has(#contest) #draginputs { border-collapse:separate !important; border-spacing:0 !important; }
                  body:has(#contest) #draginputs > tbody { display:block !important; width:100% !important; padding:8px !important; }
                  body:has(#contest) #draginputs > tbody > tr { display:grid !important; grid-template-columns:repeat(2,minmax(0,1fr)) !important; gap:7px 9px !important; width:100% !important; min-width:0 !important; max-width:100% !important; margin:0 !important; }
                  body:has(#contest) #draginputs > tbody > tr > td.hamlog-contest-full { grid-column:1 / -1 !important; }
                  body:has(#contest) #draginputs > tbody > tr > td { display:block !important; width:100% !important; min-width:0 !important; max-width:100% !important; padding:5px 3px !important; line-height:1.25 !important; }
                  body:has(#contest) #draginputs td input:not([type=hidden]) { display:block !important; width:100% !important; min-width:0 !important; max-width:100% !important; min-height:44px !important; height:auto !important; margin:4px 0 0 !important; padding:7px 9px !important; border:1px solid #b9cbd2 !important; border-radius:9px !important; background:#fff !important; color:#253b45 !important; font-size:14px !important; line-height:1.25 !important; }
                  body:has(#contest) #draginputs .hamlog-contest-action-cell { grid-column:1 / -1 !important; display:flex !important; align-items:center !important; justify-content:flex-end !important; gap:8px !important; padding:8px 3px 2px !important; border-top:1px solid #dce6e9 !important; }
                  body:has(#contest) #draginputs .hamlog-contest-action-cell #save, body:has(#contest) #draginputs .hamlog-contest-action-cell #clear { display:inline-flex !important; flex:0 0 auto !important; align-items:center !important; justify-content:center !important; gap:7px !important; min-width:112px !important; min-height:44px !important; padding:7px 10px !important; border:1px solid #bfd3d8 !important; border-radius:10px !important; background:#eff7f8 !important; color:#005e60 !important; font-weight:700 !important; text-decoration:none !important; }
                  body:has(#contest) #draginputs .hamlog-contest-action-cell #clear { color:#a12832 !important; border-color:#e5c4c7 !important; background:#fff5f5 !important; }
                  body:has(#contest) #draginputs .hamlog-contest-action-cell i { color:inherit !important; }
                  html.hamlog-mobile-dark-theme .hamlog-contest-empty-state { background:#182b35 !important; color:#f0f4f6 !important; border-color:#45616b !important; }
                  html.hamlog-mobile-dark-theme .hamlog-contest-empty-state span { color:#c3d4da !important; }
                  html.hamlog-mobile-dark-theme .hamlog-contest-empty-state .hamlog-contest-empty-icon { background:#263d47 !important; color:#8ee1d6 !important; }
                  html.hamlog-mobile-dark-theme body:has(#contest) .hamlog-contest-log-scroll { border-color:#425861 !important; background:#17262e !important; scrollbar-color:#53b9b2 #263a43 !important; }
                  html.hamlog-mobile-dark-theme body:has(#contest) .hamlog-contest-log-scroll::-webkit-scrollbar-track { background:#263a43 !important; }
                  html.hamlog-mobile-dark-theme body:has(#contest) .hamlog-contest-log-scroll::-webkit-scrollbar-thumb { background:#53b9b2 !important; border-color:#263a43 !important; }
                  html.hamlog-mobile-dark-theme body:has(#contest) .hamlog-contest-scroll-hint { border-color:#425861 !important; background:#22343c !important; color:#d0e0e5 !important; }
                  html.hamlog-mobile-dark-theme body:has(#contest) #draginputs td input:not([type=hidden]) { background:#182b35 !important; color:#f0f4f6 !important; border-color:#58737e !important; }
                  .hamlog-paper-qsl-panel label { display:block !important; margin:8px 0 5px !important; font-size:14px !important; line-height:1.25 !important; font-weight:600 !important; }
                  .hamlog-paper-qsl-panel input:not([type=checkbox]):not([type=radio]):not([type=hidden]), .hamlog-paper-qsl-panel select { min-height:46px !important; margin:0 0 6px !important; padding:6px 10px !important; border-radius:10px !important; }
                  .hamlog-paper-qsl-panel .hamlog-paper-reset-wrap { display:flex !important; flex:0 0 100% !important; justify-content:flex-end !important; align-items:center !important; width:100% !important; margin:0 !important; padding:0 2px !important; }
                  .hamlog-paper-qsl-panel .hamlog-paper-reset { display:inline-flex !important; flex:0 0 auto !important; align-items:center !important; justify-content:center !important; gap:7px !important; width:auto !important; min-width:112px !important; max-width:150px !important; height:46px !important; min-height:46px !important; max-height:46px !important; margin:0 !important; padding:0 12px !important; border-radius:12px !important; white-space:nowrap !important; }
                  .hamlog-paper-qsl-panel .hamlog-paper-reset svg { width:20px !important; height:20px !important; }
                  html.hamlog-mobile-dark-theme .hamlog-paper-qsl-panel input, html.hamlog-mobile-dark-theme .hamlog-paper-qsl-panel select { color:#f0f4f6 !important; background-color:#182b35 !important; border-color:#58737e !important; }
                }
                `;
              var enhancePaperQslFilters = function() {
                var heading = Array.from(document.querySelectorAll('body *')).find(function(element) {
                  return element.children.length < 4 && (element.innerText || element.textContent || '').replace(/\s+/g, ' ').trim() === 'Обработка бумажных QSL';
                });
                if (!heading) return;
                var panel = heading;
                while (panel && panel !== document.body) {
                  if (panel.querySelectorAll && panel.querySelectorAll('input:not([type=hidden]),select').length >= 5) break;
                  panel = panel.parentElement;
                }
                if (!panel || panel === document.body) return;
                panel.classList.add('hamlog-paper-qsl-panel');
                Array.from(panel.querySelectorAll('button,.btn,input[type=button],input[type=submit]')).forEach(function(button) {
                  var label = ((button.innerText || button.textContent || '') + ' ' + (button.title || '') + ' ' + (button.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim();
                  var rect = button.getBoundingClientRect();
                  var resetLabel = /сброс|очист|reset|refresh|обновить/i.test(label);
                  var iconOnlyWide = !label && rect.width > 90 && !!button.querySelector('svg,i,.fa,.material-icons');
                  if (!resetLabel && !iconOnlyWide) return;
                  button.classList.add('hamlog-paper-reset');
                  if (button.parentElement) button.parentElement.classList.add('hamlog-paper-reset-wrap');
                  if (!button.querySelector('.hamlog-paper-reset-label') && button.tagName !== 'INPUT') {
                    var resetText = document.createElement('span');
                    resetText.className = 'hamlog-paper-reset-label';
                    resetText.textContent = 'Сбросить';
                    button.appendChild(resetText);
                  }
                  if (!button.getAttribute('aria-label')) button.setAttribute('aria-label', 'Сбросить фильтры бумажных QSL');
                  if (!button.title) button.title = 'Сбросить фильтры';
                });
              };
              enhancePaperQslFilters();
              window.setTimeout(enhancePaperQslFilters, 500);
              window.setTimeout(enhancePaperQslFilters, 1500);
              if (!window.hamlogPaperQslObserver) {
                window.hamlogPaperQslObserver = new MutationObserver(function() { enhancePaperQslFilters(); });
                window.hamlogPaperQslObserver.observe(document.body, {childList:true,subtree:true});
              }
              var enhanceContestMobile = function() {
                if (!/\/account\/onlinecontest\.php$/i.test(location.pathname)) return;
                var translations = {
                  'back to account':'Назад в аккаунт', 'help':'Справка', 'test mode':'Тестовый режим', 'contest':'Соревнование',
                  'select contest…':'Выберите соревнование…', 'select contest...':'Выберите соревнование…', 'contest settings':'Настройки соревнования', 'default view':'Вид по умолчанию',
                  'show cluster':'Показывать DX-кластер', 'real-time':'В реальном времени', 'select a contest to start logging':'Выберите соревнование выше, чтобы начать запись QSO',
                  '#':'№', 'time':'Время UTC', 'callsign':'Позывной', 'band':'Диапазон', 'mode':'Режим', 'rsts':'RST передан', 'rstr':'RST получен',
                  'name':'Имя', 'qth':'QTH', 'state':'Штат / область', 'county':'Район', 'qthloc':'Локатор', 'comment':'Заметка',
                  'save':'Сохранить', 'clear':'Очистить поля', 'today':'Сегодня', 'close':'Закрыть', 'cancel':'Отмена',
                  'exchange':'Обмен', 'my callsign':'Мой позывной', 'contest time':'Время соревнования', 'select a contest':'Выберите соревнование',
                  'score':'Счёт', 'total':'Всего', 'qsos':'Связи', 'pts':'Очки', 'mult':'Множители', 'rates':'Темп связей',
                  'last 10 min':'За 10 мин', 'last 60 min':'За 60 мин', 'best hour':'Лучший час', '1 mult':'1 множитель',
                  'multipliers':'Множители', 'current call':'Текущая связь', 'available now':'Доступно сейчас',
                  'operator':'Оператор', 'frequency, khz':'Частота (кГц)', 'cw speed':'Скорость CW', 'cw decoder':'Декодер CW',
                  'my qth':'Моя станция (QTH)', 'radio connection':'Подключение радио', 'loading settings...':'Загрузка настроек…',
                  'ptt':'PTT', 'idle':'Ожидание', 'cat / ptt / cw':'Настройки CAT / PTT / CW', 'save settings':'Сохранить настройки',
                  'complete required contest settings':'Заполните настройки соревнования', 'run':'Работа в эфире', 's&p':'Поиск и вызов'
                  ,'entry setup':'Настройка заявки', 'operating location':'Место работы',
                  'choose your operating location to set up your exchange.':'Выберите место работы, чтобы настроить передаваемый обмен.',
                  'entry group / category':'Группа / категория', 'entry band':'Диапазон заявки', 'all bands':'Все диапазоны',
                  'power':'Мощность', 'low':'Низкая', 'single operator':'Один оператор', 'online scoring':'Передача результата онлайн',
                  'send my scoring to contest online scoreboard (contestonlinescore.com)':'Отправлять результат на Contest Online ScoreBoard (contestonlinescore.com)',
                  'behavior':'Параметры обмена', 'send 0 as t, 9 as n in serial numbers':'Передавать 0 как T, а 9 как N в номерах',
                  'select...':'Выберите…'
                };
                document.querySelectorAll('.modal').forEach(function(modal) {
                  var heading = modal.querySelector('.modal-title, .modal-header h1, .modal-header h2, .modal-header h3');
                  var headingText = (heading && (heading.textContent || '').trim()) || '';
                  if (/настройки соревнования|contest settings/i.test(headingText)) {
                    modal.classList.add('hamlog-contest-settings-modal');
                    var dialog = modal.querySelector('.modal-dialog');
                    if (dialog) dialog.classList.add('contest-settings-dialog');
                  }
                });
                var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                var textNodes = [];
                while (walker.nextNode()) textNodes.push(walker.currentNode);
                textNodes.forEach(function(node) {
                  var value = (node.nodeValue || '').replace(/\s+/g, ' ').trim();
                  var translated = translations[value.toLowerCase()];
                  if (translated) node.nodeValue = node.nodeValue.replace(value, translated);
                });
                if (window.hamlogContestI18n) Object.keys(window.hamlogContestI18n).forEach(function(key) {
                  if (translations[key.toLowerCase()]) window.hamlogContestI18n[key] = translations[key.toLowerCase()];
                });
                var contestSelect = document.getElementById('contest');
                if (contestSelect) {
                  contestSelect.setAttribute('aria-label', 'Выберите соревнование');
                  if (!contestSelect.hamlogMobileChangeHandler) {
                    contestSelect.hamlogMobileChangeHandler = true;
                    contestSelect.addEventListener('change', function() {
                      window.setTimeout(enhanceContestMobile, 0);
                      window.setTimeout(enhanceContestMobile, 400);
                      window.setTimeout(enhanceContestMobile, 1200);
                    });
                  }
                }
                document.querySelectorAll('#draginputs td[id^="pos-"]').forEach(function(field) {
                  var id = field.id.replace('pos-', '');
                  field.classList.add('hamlog-contest-pos-' + id);
                  if (id === '23' || id === '21') field.classList.add('hamlog-contest-full');
                });
                var actionCell = document.querySelector('#draginputs .qso-field-actions');
                if (actionCell) actionCell.classList.add('hamlog-contest-action-cell');
                if (actionCell && actionCell.parentElement) actionCell.parentElement.classList.remove('hamlog-contest-action-row');
                var lastQso = document.getElementById('lastqso');
                var lastQsoWrap = lastQso && lastQso.closest('.contest-lastqso-wrap');
                if (lastQsoWrap) lastQsoWrap.classList.toggle('hamlog-contest-empty-lastqso', !(lastQso.innerText || lastQso.textContent || '').trim());
                var settingsNotice = document.getElementById('contest-settings-notice');
                if (settingsNotice && lastQsoWrap && lastQsoWrap.parentElement) {
                  settingsNotice.classList.add('hamlog-mobile-contest-settings-notice');
                  if (settingsNotice.nextElementSibling !== lastQsoWrap) lastQsoWrap.parentElement.insertBefore(settingsNotice, lastQsoWrap);
                }
                var contestLog = document.getElementById('qsos');
                if (lastQso && contestLog) {
                  lastQso.classList.add('hamlog-contest-log-scroll');
                  lastQso.setAttribute('role', 'region');
                  lastQso.setAttribute('aria-label', 'Журнал связей соревнования. Прокручивайте по горизонтали, чтобы увидеть остальные столбцы.');
                  lastQso.setAttribute('tabindex', '0');
                  if (!lastQso.querySelector('.hamlog-contest-scroll-hint')) {
                    var scrollHint = document.createElement('div');
                    scrollHint.className = 'hamlog-contest-scroll-hint';
                    scrollHint.textContent = 'Список связей соревнования. Проведите по таблице в сторону, чтобы увидеть все столбцы.';
                    lastQso.insertBefore(scrollHint, contestLog);
                  }
                }
                [[document.getElementById('save'), 'Записать', 'Записать QSO в журнал соревнований'], [document.getElementById('clear'), 'Очистить', 'Очистить поля формы']].forEach(function(pair) {
                  var link = pair[0];
                  if (!link) return;
                  link.setAttribute('aria-label', pair[2]);
                  link.title = pair[2];
                  if (!link.querySelector('.hamlog-contest-action-label')) {
                    var label = document.createElement('span');
                    label.className = 'hamlog-contest-action-label';
                    label.textContent = pair[1];
                    link.appendChild(label);
                  }
                });
                var empty = document.getElementById('hamlog-contest-empty-state');
                if (document.body.classList.contains('contest-awaiting-selection')) {
                  if (!empty) {
                    empty = document.createElement('section');
                    empty.id = 'hamlog-contest-empty-state';
                    empty.className = 'hamlog-contest-empty-state';
                    empty.innerHTML = '<span class="hamlog-contest-empty-icon" aria-hidden="true">⚑</span><div><strong>Сначала выберите соревнование</strong><span>После выбора здесь появится журнал и форма записи QSO.</span></div>';
                    var main = document.querySelector('main');
                    if (main) main.insertBefore(empty, main.firstChild);
                  }
                } else if (empty) empty.remove();
              };
              enhanceContestMobile();
              window.setTimeout(enhanceContestMobile, 500);
              window.setTimeout(enhanceContestMobile, 1500);
              if (!window.hamlogContestMobileObserver && document.body) {
                window.hamlogContestMobileObserver = new MutationObserver(function(records) {
                  if (records.some(function(record) {
                    return record.type === 'childList' || (record.type === 'attributes' && record.target.classList && record.target.classList.contains('modal'));
                  })) enhanceContestMobile();
                });
                window.hamlogContestMobileObserver.observe(document.body, {childList:true,subtree:true,attributes:true,attributeFilter:['class']});
              }
              var syncHamlogTheme = function() {
                var parseColor = function(value) {
                  var match = (value || '').match(/rgba?\(([^)]+)\)/i);
                  if (!match) return null;
                  var parts = match[1].split(',').map(function(part) { return parseFloat(part); });
                  if (parts.length > 3 && parts[3] === 0) return null;
                  return parts.slice(0, 3);
                };
                var color = parseColor(getComputedStyle(document.body).backgroundColor) || parseColor(getComputedStyle(document.documentElement).backgroundColor);
                var dark = !!color && (0.2126 * color[0] + 0.7152 * color[1] + 0.0722 * color[2]) / 255 < 0.35;
                document.documentElement.classList.toggle('hamlog-mobile-dark-theme', dark);
                if (window.HamlogNativeTheme && window.HamlogNativeTheme.postMessage) {
                  try { window.HamlogNativeTheme.postMessage('theme:' + dark); } catch (error) { /* Keep page enhancements alive if the native bridge is unavailable. */ }
                }
              };
              syncHamlogTheme();
              window.setTimeout(syncHamlogTheme, 500);
              window.setTimeout(syncHamlogTheme, 1500);
              if (!window.hamlogThemeObserver) {
                window.hamlogThemeObserver = new MutationObserver(syncHamlogTheme);
                window.hamlogThemeObserver.observe(document.documentElement, {attributes:true,subtree:true,attributeFilter:['class','style']});
              }
              var collapseFloatingAgent = function() {
                if (window.innerWidth > 600) return;
                var toggle = Array.from(document.querySelectorAll('button,[role="button"],a'))
                  .find(function(el) { return /CAT\s*\/\s*PTT\s*\/\s*CW/i.test((el.innerText || el.textContent || '').trim()); });
                if (!toggle) return;
                for (var panel = toggle.parentElement; panel && panel !== document.body; panel = panel.parentElement) {
                  if (panel.hasAttribute('data-hamlog-mobile-agent-hidden')) return;
                  var rect = panel.getBoundingClientRect();
                  if (rect.width >= window.innerWidth * 0.68 && rect.height >= window.innerHeight * 0.25 && rect.height <= window.innerHeight * 0.9) {
                    panel.setAttribute('data-hamlog-mobile-agent-hidden', 'true');
                    panel.style.setProperty('display', 'none', 'important');
                    return;
                  }
                }
              };
              var enhanceHqslMobileActions = function() {
                var documents = [document];
                Array.from(document.querySelectorAll('iframe')).forEach(function(frame) {
                  try { if (frame.contentDocument) documents.push(frame.contentDocument); } catch (_) {}
                });
                var onHqslPage = documents.some(function(doc) {
                  return /\/account\/(?:inbound|hqsl|qsl)[^/]*\.php$/i.test(doc.location.pathname);
                });
                if (!onHqslPage) return;
                documents.forEach(function(doc) {
                  if (!/^ru(?:-|$)/i.test(doc.documentElement.lang || '')) return;
                  var status = doc.getElementById('inboundqsl-pack-status');
                  var translateStatus = function() {
                    if (status && (status.textContent || '').trim() === 'Select up to 50 confirmed cards') {
                      status.textContent = 'Выберите до 50 подтверждённых карточек';
                    }
                  };
                  translateStatus();
                  var pageWindow = doc.defaultView;
                  if (status && pageWindow && !status.hamlogRussianObserver) {
                    status.hamlogRussianObserver = new pageWindow.MutationObserver(translateStatus);
                    status.hamlogRussianObserver.observe(status, {childList:true,characterData:true,subtree:true});
                  }
                  var cardModal = doc.getElementById('qslview');
                  var translateCardDownload = function() {
                    if (!cardModal) return;
                    cardModal.querySelectorAll('.inboundqsl-card-links a').forEach(function(link) {
                      if ((link.textContent || '').trim() === 'Download the HQSL card') {
                        link.textContent = 'Скачать HQSL-карточку';
                      }
                    });
                  };
                  translateCardDownload();
                  if (cardModal && pageWindow && !cardModal.hamlogRussianObserver) {
                    cardModal.hamlogRussianObserver = new pageWindow.MutationObserver(translateCardDownload);
                    cardModal.hamlogRussianObserver.observe(cardModal, {childList:true,characterData:true,subtree:true});
                  }
                });
                var tables = documents.reduce(function(all, doc) { return all.concat(Array.from(doc.querySelectorAll('table'))); }, []);
                var readHeaders = function(candidate) {
                  var headerCells = Array.from(candidate.querySelectorAll('thead th,thead td'));
                  if (!headerCells.length) {
                    var firstRow = candidate.querySelector('tr');
                    headerCells = firstRow ? Array.from(firstRow.querySelectorAll(':scope > th,:scope > td')) : [];
                  }
                  return headerCells.map(function(th) {
                    return (th.innerText || th.textContent || '').replace(/\s+/g, ' ').trim();
                  });
                };
                var matchesLogHeaders = function(candidate) {
                  var headers = readHeaders(candidate).join(' ');
                  return /дата|date/i.test(headers) && /время|time/i.test(headers) && /диапазон|band/i.test(headers) && /(?:^|\s)(?:от|позывной|call)(?:\s|$)/i.test(headers);
                };
                var table = tables.find(function(candidate) {
                  return matchesLogHeaders(candidate) && /hqsl|qsl|cfm/i.test(readHeaders(candidate).join(' '));
                }) || tables.find(function(candidate) {
                  return matchesLogHeaders(candidate) && candidate.querySelector('tbody input[type="checkbox"],tbody a[href*="qsl" i],tbody a[title*="qsl" i]');
                }) || tables.find(matchesLogHeaders) || tables
                  .filter(function(candidate) { return candidate.querySelectorAll('tbody tr').length >= 2; })
                  .sort(function(left, right) { return right.querySelectorAll('tbody tr').length - left.querySelectorAll('tbody tr').length; })[0];
                if (!table) return;
                var ownerDocument = table.ownerDocument;
                table.style.setProperty('display', 'block', 'important');
                table.style.setProperty('width', '100%', 'important');
                table.style.setProperty('min-width', '0', 'important');
                table.style.setProperty('max-width', '100%', 'important');
                for (var parent = table.parentElement, depth = 0; parent && parent !== document.body && depth < 8; parent = parent.parentElement, depth++) {
                  parent.style.setProperty('width', '100%', 'important');
                  parent.style.setProperty('min-width', '0', 'important');
                  parent.style.setProperty('max-width', '100%', 'important');
                  if (typeof parent.className === 'string' && /\bcol-(?:xs-|sm-|md-|lg-|xl-)?\d+\b/.test(parent.className)) {
                    parent.style.setProperty('flex', '0 0 100%', 'important');
                  }
                }
                var hqslCss = ownerDocument.getElementById('hamlog-hqsl-mobile-actions');
                if (!hqslCss) {
                  hqslCss = ownerDocument.createElement('style');
                  hqslCss.id = 'hamlog-hqsl-mobile-actions';
                  ownerDocument.head.appendChild(hqslCss);
                }
                hqslCss.textContent = `
                  @media (max-width: 600px) {
                    .hamlog-mobile-cards { border-collapse:separate !important; border-spacing:0 !important; }
                    .hamlog-mobile-cards th:last-child, .hamlog-mobile-cards td:last-child {
                      position:sticky !important; right:0 !important; z-index:3 !important;
                      background-color:#fff !important; box-shadow:-5px 0 8px rgba(0,0,0,.14) !important;
                    }
                    .hamlog-mobile-cards th:last-child {
                      z-index:4 !important; width:112px !important; min-width:112px !important; max-width:112px !important;
                      padding:4px !important; font-size:12px !important; white-space:normal !important;
                    }
                    .hamlog-mobile-cards td:last-child { width:112px !important; min-width:112px !important; max-width:112px !important; padding:4px !important; white-space:normal !important; }
                    .hamlog-mobile-cards td:last-child .btn {
                      display:flex !important; align-items:center !important; justify-content:center !important;
                      width:100% !important; min-width:0 !important; min-height:42px !important; margin:0 0 4px !important;
                      padding:3px 4px !important; font-size:12px !important; white-space:normal !important; text-align:center !important; text-transform:none !important;
                    }
                    #qslview .inboundqsl-card-links a { display:inline-flex !important; align-items:center !important; justify-content:center !important; min-height:44px !important; padding:8px 12px !important; font-weight:700 !important; text-decoration:underline !important; }
                    html.hamlog-mobile-dark-theme #qslview .inboundqsl-card-links a { color:#80deea !important; }
                  }
                `;
                table.querySelectorAll('tbody td:last-child .btn, tbody td:last-child button, tbody td:last-child a').forEach(function(button) {
                  var label = ((button.title || '') + ' ' + (button.getAttribute('aria-label') || '') + ' ' + (button.innerText || button.textContent || '')).trim().toUpperCase();
                  if (/ПРОСМ|VIEWED/.test(label)) {
                    if ((button.textContent || '').trim() !== 'Просмотрено') button.textContent = 'Просмотрено';
                    button.setAttribute('aria-label', 'Отметить HQSL как просмотренную');
                    button.title = 'Отметить HQSL как просмотренную';
                  } else if (/ОТКЛОН|REJECT/.test(label)) {
                    if ((button.textContent || '').trim() !== 'Отклонить') button.textContent = 'Отклонить';
                    button.setAttribute('aria-label', 'Отклонить HQSL');
                  }
                });
                // Turn the wide desktop HQSL grid into readable cards on phones. Keep every
                // column and the original action buttons; only replace the horizontal scroll.
                var headers = readHeaders(table);
                var callIndex = headers.findIndex(function(value) { return /^от$|позывной|корреспондент|\bcall\b/i.test(value); });
                var hqslIndex = headers.findIndex(function(value) { return /\bhqsl\b/i.test(value); });
                if (hqslIndex < 0) {
                  var firstDataRow = table.querySelector('tbody tr');
                  if (firstDataRow) hqslIndex = Array.from(firstDataRow.children).findIndex(function(cell) {
                    return !!cell.querySelector('input[type="checkbox"],a[href*="qsl" i],a[title*="qsl" i]');
                  });
                }
                var primaryIndices = new Set(headers.map(function(value, index) {
                  return index === hqslIndex || /^(от|позывной|корреспондент)|\bcall\b|дата|\bdate\b|время|\btime\b|диапазон|\bband\b|модуляц|режим|\bmode\b|rst\s*r|принят|\bhqsl\b/i.test(value) ? index : -1;
                }).filter(function(index) { return index >= 0; }));
                table.querySelectorAll('tbody tr').forEach(function(row) {
                  if (row.matches('.dataTables_empty') || row.querySelector('td.dataTables_empty,td[colspan]')) {
                    row.classList.remove('hamlog-hqsl-card', 'hamlog-hqsl-expanded');
                    row.classList.add('hamlog-hqsl-empty-row');
                    row.querySelectorAll('.hamlog-hqsl-details').forEach(function(button) { button.remove(); });
                    return;
                  }
                  row.classList.remove('hamlog-hqsl-empty-row');
                  var cells = Array.from(row.children).filter(function(cell) { return cell.tagName === 'TD'; });
                  Array.from(row.children).forEach(function(cell, index) {
                    if (cell.tagName === 'TD' && !cell.hasAttribute('data-label')) {
                      cell.setAttribute('data-label', headers[index] || 'Данные');
                    }
                    if (cell.tagName === 'TD') {
                      var isActionCell = index === cells.length - 1 || /действия|actions?/i.test(headers[index] || '');
                      cell.classList.toggle('hamlog-hqsl-primary', primaryIndices.has(index) || isActionCell);
                      cell.classList.toggle('hamlog-hqsl-extra', !primaryIndices.has(index) && !isActionCell);
                      if (index === callIndex) cell.classList.add('hamlog-hqsl-call-cell');
                      if (isActionCell) cell.classList.add('hamlog-hqsl-actions-cell');
                    }
                  });
                  row.classList.add('hamlog-hqsl-card');
                  var hqslCell = hqslIndex >= 0 ? cells[hqslIndex] : null;
                  if (hqslCell) {
                    hqslCell.classList.add('hamlog-hqsl-icons-cell');
                    var controls = Array.from(hqslCell.querySelectorAll('input[type="checkbox"],a,button'));
                    controls.filter(function(control) { return control.tagName === 'A' || control.tagName === 'BUTTON'; }).forEach(function(link, linkIndex) {
                      var signedLink = linkIndex > 0;
                      link.classList.add(signedLink ? 'hamlog-hqsl-signature-link' : 'hamlog-hqsl-card-link');
                      var description = signedLink ? 'Открыть подписанную HQSL-карточку' : 'Открыть HQSL-карточку';
                      link.setAttribute('aria-label', description);
                      link.setAttribute('title', description);
                    });
                    controls.filter(function(control) { return control.tagName === 'INPUT'; }).forEach(function(box) {
                      box.classList.add('hamlog-hqsl-select-box');
                      box.setAttribute('aria-label', 'Выбрать HQSL-карточку для скачивания');
                    });
                    var iconRow = hqslCell.querySelector('.hamlog-hqsl-icon-row');
                    if (!iconRow) {
                      iconRow = ownerDocument.createElement('div');
                      iconRow.className = 'hamlog-hqsl-icon-row';
                      hqslCell.appendChild(iconRow);
                    }
                    controls.forEach(function(control) {
                      if (control.parentElement !== iconRow) iconRow.appendChild(control);
                    });
                  }
                  var callCell = callIndex >= 0 ? cells[callIndex] : cells[0];
                  if (callCell && !callCell.querySelector('.hamlog-hqsl-details')) {
                    var detailsButton = ownerDocument.createElement('button');
                    detailsButton.type = 'button';
                    detailsButton.className = 'hamlog-hqsl-details';
                    detailsButton.textContent = 'Подробнее';
                    detailsButton.setAttribute('aria-expanded', 'false');
                    detailsButton.addEventListener('click', function(event) {
                      event.preventDefault(); event.stopPropagation();
                      var expanded = row.classList.toggle('hamlog-hqsl-expanded');
                      detailsButton.textContent = expanded ? 'Свернуть' : 'Подробнее';
                      detailsButton.setAttribute('aria-expanded', String(expanded));
                    });
                    callCell.appendChild(detailsButton);
                  }
                });
                table.classList.add('hamlog-mobile-cards');
                var cardCss = ownerDocument.getElementById('hamlog-hqsl-mobile-cards');
                if (!cardCss) {
                  cardCss = ownerDocument.createElement('style');
                  cardCss.id = 'hamlog-hqsl-mobile-cards';
                  ownerDocument.head.appendChild(cardCss);
                }
                cardCss.textContent = `
                    .hamlog-mobile-cards { display:block !important; width:100% !important; min-width:0 !important; max-width:100% !important; table-layout:auto !important; }
                    .hamlog-mobile-cards thead { display:none !important; }
                    .hamlog-mobile-cards tbody { display:block !important; width:100% !important; }
                    .hamlog-mobile-cards tbody tr { display:grid !important; grid-template-columns:repeat(2,minmax(0,1fr)) !important; grid-auto-rows:auto !important; align-items:start !important; height:auto !important; min-height:0 !important; overflow:visible !important; gap:3px 10px !important; width:100% !important; margin:0 0 10px !important; padding:10px !important; border:1px solid #dce5e8 !important; border-radius:14px !important; background:#fff !important; box-shadow:0 2px 6px rgba(15,35,48,.08) !important; }
                    .hamlog-mobile-cards tbody tr.hamlog-hqsl-empty-row { display:block !important; width:100% !important; min-height:0 !important; margin:0 !important; padding:12px 4px !important; border:0 !important; border-radius:0 !important; background:transparent !important; box-shadow:none !important; color:#607782 !important; text-align:center !important; }
                    .hamlog-mobile-cards tbody tr.hamlog-hqsl-empty-row td { display:block !important; width:100% !important; min-width:0 !important; padding:8px 4px !important; color:inherit !important; text-align:center !important; }
                    .hamlog-mobile-cards tbody tr.hamlog-hqsl-empty-row td::before { display:none !important; content:none !important; }
                    .hamlog-mobile-cards tbody td { display:block !important; position:static !important; grid-column:auto !important; height:auto !important; min-height:0 !important; width:100% !important; min-width:0 !important; max-width:100% !important; margin:0 !important; padding:4px 2px !important; border:0 !important; background:transparent !important; box-shadow:none !important; white-space:normal !important; overflow:visible !important; overflow-wrap:anywhere !important; line-height:1.25 !important; text-align:left !important; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-extra { display:none !important; }
                    .hamlog-mobile-cards tbody tr.hamlog-hqsl-expanded td.hamlog-hqsl-extra { display:block !important; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-icons-cell { display:block !important; min-height:50px !important; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-icons-cell::before { display:block !important; width:100% !important; margin:0 0 5px !important; }
                    .hamlog-mobile-cards .hamlog-hqsl-icon-row { display:flex !important; flex-flow:row nowrap !important; align-items:center !important; justify-content:flex-start !important; gap:8px !important; width:max-content !important; max-width:100% !important; min-height:44px !important; position:static !important; clear:both !important; }
                    .hamlog-mobile-cards .hamlog-hqsl-icon-row > * { float:none !important; position:static !important; inset:auto !important; transform:none !important; margin:0 !important; }
                    .hamlog-mobile-cards .hamlog-hqsl-select-box { display:block !important; flex:0 0 24px !important; align-self:center !important; box-sizing:border-box !important; width:24px !important; height:24px !important; min-width:24px !important; min-height:24px !important; padding:0 !important; vertical-align:middle !important; accent-color:#00696b !important; }
                    .hamlog-mobile-cards .hamlog-hqsl-card-link, .hamlog-mobile-cards .hamlog-hqsl-signature-link { display:inline-flex !important; align-items:center !important; justify-content:center !important; flex:0 0 44px !important; box-sizing:border-box !important; width:44px !important; height:44px !important; min-width:44px !important; min-height:44px !important; max-width:44px !important; max-height:44px !important; padding:0 !important; border:1px solid #b9d3d8 !important; border-radius:10px !important; background:#eff7f8 !important; color:#005e60 !important; font-size:20px !important; line-height:1 !important; text-decoration:none !important; }
                    .hamlog-mobile-cards .hamlog-hqsl-signature-link { display:none !important; }
                    .hamlog-mobile-cards tr.hamlog-hqsl-expanded .hamlog-hqsl-signature-link { display:inline-flex !important; }
                    html.hamlog-mobile-dark-theme .hamlog-mobile-cards .hamlog-hqsl-card-link, html.hamlog-mobile-dark-theme .hamlog-mobile-cards .hamlog-hqsl-signature-link { border-color:#45616b !important; background:#263d47 !important; color:#c0f1ea !important; }
                    .hamlog-mobile-cards tbody td:last-child { position:static !important; right:auto !important; z-index:auto !important; width:100% !important; min-width:0 !important; max-width:100% !important; background:transparent !important; box-shadow:none !important; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-call-cell, .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell { grid-column:1 / -1 !important; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-call-cell { position:relative !important; min-height:44px !important; padding-right:110px !important; }
                    .hamlog-mobile-cards tbody td[data-label]::before { content:attr(data-label); display:block; margin:0 0 3px; color:#607782; font-size:11px; line-height:1.2; font-weight:700; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell { display:grid !important; grid-template-columns:repeat(2,minmax(0,1fr)) !important; align-items:center !important; gap:7px !important; padding-top:8px !important; border-top:1px solid #e6edef !important; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell::before { grid-column:1 / -1 !important; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell > div, .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell .btn-group, .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell .btn-group-vertical { display:contents !important; }
                    .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell .btn, .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell button, .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell a { display:flex !important; align-items:center !important; justify-content:center !important; width:100% !important; min-width:0 !important; min-height:42px !important; margin:0 !important; padding:5px 4px !important; font-size:13px !important; line-height:1.15 !important; white-space:normal !important; overflow-wrap:anywhere !important; }
                    .hamlog-mobile-cards .hamlog-hqsl-details { display:block !important; position:absolute !important; top:50% !important; right:2px !important; transform:translateY(-50%) !important; width:auto !important; min-height:34px !important; margin:0 !important; padding:4px 9px !important; border:1px solid #b9d3d8 !important; border-radius:8px !important; background:#eff7f8 !important; color:#005e60 !important; font-size:12px !important; font-weight:700 !important; }
                    html.hamlog-mobile-dark-theme .hamlog-mobile-cards tbody tr { border-color:#344952 !important; background:#17262e !important; color:#e9f1f4 !important; }
                    html.hamlog-mobile-dark-theme .hamlog-mobile-cards tbody tr.hamlog-hqsl-empty-row { background:transparent !important; color:#a8bdc7 !important; }
                    html.hamlog-mobile-dark-theme .hamlog-mobile-cards tbody td { color:#e9f1f4 !important; }
                    html.hamlog-mobile-dark-theme .hamlog-mobile-cards tbody td[data-label]::before { color:#a8bdc7 !important; }
                    html.hamlog-mobile-dark-theme .hamlog-mobile-cards tbody td.hamlog-hqsl-actions-cell { border-top-color:#344952 !important; }
                    html.hamlog-mobile-dark-theme .hamlog-mobile-cards .hamlog-hqsl-details { border-color:#45616b !important; background:#263d47 !important; color:#c0f1ea !important; }
                    .dataTables_wrapper .dataTables_paginate { display:flex !important; flex-wrap:wrap !important; justify-content:center !important; float:none !important; width:100% !important; white-space:normal !important; overflow:visible !important; }
                    .dataTables_wrapper .dataTables_paginate ul, .dataTables_wrapper .dataTables_paginate ul.pagination { display:flex !important; flex-wrap:wrap !important; justify-content:center !important; max-width:100% !important; padding:0 !important; }
                    .dataTables_wrapper .dataTables_filter, .dataTables_wrapper .dataTables_filter label { display:flex !important; flex-wrap:wrap !important; align-items:center !important; gap:6px !important; float:none !important; width:100% !important; }
                    .dataTables_wrapper .dataTables_filter input { width:100% !important; max-width:100% !important; margin:0 !important; }
                `;
                // DataTables inserts rows asynchronously. Observe only direct tbody row changes:
                // watching the whole page made our own icon wrapping trigger this enhancer forever.
                var ownerWindow = ownerDocument.defaultView;
                var tableBody = table.tBodies && table.tBodies[0];
                if (ownerWindow && tableBody && ownerWindow.hamlogHqslObservedBody !== tableBody) {
                  if (ownerWindow.hamlogHqslMobileObserver) ownerWindow.hamlogHqslMobileObserver.disconnect();
                  ownerWindow.hamlogHqslObservedBody = tableBody;
                  ownerWindow.hamlogHqslMobileObserver = new ownerWindow.MutationObserver(function(records) {
                    if (records.some(function(record) { return record.target === tableBody && record.addedNodes.length > 0; })) {
                      ownerWindow.requestAnimationFrame(enhanceHqslMobileActions);
                    }
                  });
                  ownerWindow.hamlogHqslMobileObserver.observe(tableBody, {childList:true});
                }
              };
              collapseFloatingAgent();
              enhanceHqslMobileActions();
              window.setTimeout(collapseFloatingAgent, 500);
              window.setTimeout(collapseFloatingAgent, 1500);
              window.setTimeout(enhanceHqslMobileActions, 500);
              window.setTimeout(enhanceHqslMobileActions, 1500);
              if (!window.hamlogHqslMobileRetry) {
                var hqslMobileAttempts = 0;
                window.hamlogHqslMobileRetry = window.setInterval(function() {
                  enhanceHqslMobileActions();
                  hqslMobileAttempts++;
                  var mobileCardsReady = !!document.querySelector('.hamlog-mobile-cards') || Array.from(document.querySelectorAll('iframe')).some(function(frame) {
                    try { return !!frame.contentDocument?.querySelector('.hamlog-mobile-cards'); } catch (_) { return false; }
                  });
                  if (mobileCardsReady || hqslMobileAttempts >= 30) {
                    window.clearInterval(window.hamlogHqslMobileRetry);
                    window.hamlogHqslMobileRetry = null;
                  }
                }, 1000);
              }
              if (!window.hamlogAgentMobileObserver) {
                window.hamlogAgentMobileObserver = new MutationObserver(collapseFloatingAgent);
                window.hamlogAgentMobileObserver.observe(document.body, {childList:true,subtree:true});
              }
              if (/\/account\/(?:online|outboundqsl)\.php$/i.test(location.pathname)) {
                var translateOnlineLabels = function() {
                  var translations = {
                    'entire log':'Весь журнал', 'back to account':'Назад в аккаунт',
                    'old version':'Старая версия', 'help':'Справка',
                    'my callsign':'Мой позывной', 'operator':'Оператор', 'band':'Диапазон', 'mode':'Режим',
                    'frequency, khz':'Частота (кГц)', 'frequency, mhz':'Частота (МГц)', 'my qth':'Моя станция (QTH)',
                    'offline ready':'Готов к работе офлайн', 'preparing offline':'Подготовка офлайн-режима…',
                    'cw speed':'Скорость CW', 'cw decoder':'Декодер CW', 'sun':'Вс', 'mon':'Пн', 'tue':'Вт', 'wed':'Ср', 'thu':'Чт', 'fri':'Пт', 'sat':'Сб',
                    'audio input':'Аудиовход', 'auto':'Авто', 'missing only':'Только отсутствующие',
                    'nearby spotters':'Ближайшие наблюдатели', 'type text':'Введите текст', 'my qth locator':'Локатор моей станции', 'select your rda':'Выберите свой район RDA',
                    'time, utc':'Время UTC', 'name':'Имя', 'show cluster':'Показывать DX-кластер',
                    'show call info':'Показывать сведения о корреспонденте', 'dx radar':'DX-радар',
                    'real-time':'Обновлять журнал в реальном времени', 'install as app':'Установить как приложение',
                    'not connected':'Не подключён', 'my activation':'Моя активность',
                    'start / resume':'Начать / продолжить активность', 'idle':'Не активно',
                    'cat / ptt / cw':'Настройки CAT / PTT / CW', 'callsign':'Позывной', 'time':'Время',
                    'qso date':'Дата QSO', 'rst sent':'RST передан', 'rst received':'RST получен',
                    'report sent':'Переданный рапорт', 'report received':'Полученный рапорт',
                    'save':'Записать QSO', 'save qso':'Записать QSO', 'log qso':'Записать QSO',
                    'add qso':'Добавить QSO', 'submit qso':'Передать QSO в журнал'
                  };
                  var translateValue = function(value) {
                    var key = (value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (translations[key]) return translations[key];
                    var longer = Object.keys(translations).find(function(known) {
                      return key.indexOf(known) === 0 && /^[\s▾▼…:]/.test(key.slice(known.length));
                    });
                    return longer ? translations[longer] : null;
                  };
                  var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                  var nodes = [];
                  while (walker.nextNode()) nodes.push(walker.currentNode);
                  nodes.forEach(function(node) {
                    var current = (node.nodeValue || '').trim();
                    var translated = translateValue(current);
                    if (translated) node.nodeValue = node.nodeValue.replace(current, translated);
                  });
                  document.querySelectorAll('[title],[aria-label],[placeholder]').forEach(function(el) {
                    ['title','aria-label','placeholder'].forEach(function(attribute) {
                      var value = el.getAttribute(attribute);
                      var translated = translateValue(value);
                      if (translated) el.setAttribute(attribute, translated);
                    });
                  });
                  document.querySelectorAll('button,a,[role="button"],input[type="submit"]').forEach(function(el) {
                    var iconMetadata = Array.from(el.querySelectorAll('*')).map(function(child) {
                      return [child.id, child.className, child.getAttribute('title'), child.getAttribute('aria-label')].join(' ');
                    }).join(' ');
                    var metadata = [el.id, el.className, el.getAttribute('title'), el.getAttribute('aria-label'), el.value, iconMetadata].join(' ').toLowerCase();
                    if (/(?:eraser|clear|reset|trash|очист|сброс)/i.test(metadata)) {
                      el.classList.add('hamlog-mobile-qso-clear');
                      el.setAttribute('aria-label', 'Очистить поля QSO');
                      el.setAttribute('title', 'Очистить поля QSO');
                      if (el.tagName === 'INPUT') el.value = 'Очистить поля';
                      else if (!/[A-Za-zА-Яа-я]/.test((el.innerText || el.textContent || '').trim())) el.textContent = 'Очистить поля';
                      return;
                    }
                    if (!/(?:floppy|disk|save|сохран|fa-save|fa-floppy)/i.test(metadata)) return;
                    el.classList.add('hamlog-mobile-qso-save');
                    el.setAttribute('aria-label', 'Записать QSO в журнал HAMLOG');
                    el.setAttribute('title', 'Записать QSO в журнал HAMLOG');
                    if (el.tagName === 'INPUT') el.value = 'Записать QSO';
                    else if (!/[A-Za-zА-Яа-я]/.test((el.innerText || el.textContent || '').trim()) || /^(?:save|save qso|log qso|add qso|записать qso|сохранить)$/i.test((el.innerText || el.textContent || '').trim())) {
                      if ((el.textContent || '').trim() !== 'Записать QSO') el.textContent = 'Записать QSO';
                    }
                    var form = el.closest('form') || document.getElementById('draginputs')?.parentElement;
                    for (var parent = el.parentElement; parent; parent = parent.parentElement) {
                      var position = getComputedStyle(parent).position;
                      if (position === 'fixed' || position === 'sticky') {
                        parent.style.setProperty('position', 'static', 'important');
                        parent.style.setProperty('inset', 'auto', 'important');
                        parent.style.setProperty('transform', 'none', 'important');
                        parent.style.setProperty('width', '100%', 'important');
                        parent.style.setProperty('max-width', '100%', 'important');
                      }
                      if (parent === form) break;
                    }
                  });
                  document.querySelectorAll('a,button,.btn').forEach(function(el) {
                    var text = (el.innerText || el.textContent || '').trim();
                    if (/^(Install as App|Установить как приложение)$/i.test(text)) {
                      el.style.setProperty('display','none','important');
                      el.setAttribute('aria-hidden','true');
                    }
                  });
                  var agentHeading = Array.from(document.querySelectorAll('body *')).find(function(el) {
                    return el.children.length === 0 && /^(HAMLOG\s+Agent)$/i.test((el.innerText || el.textContent || '').trim());
                  });
                  if (agentHeading) {
                    var agentCard = agentHeading.parentElement;
                    for (var node = agentHeading; node && node !== document.body; node = node.parentElement) {
                      if ((node.innerText || '').toLowerCase().indexOf('cat / ptt / cw') >= 0) { agentCard = node; break; }
                    }
                    var cardText = (agentCard && agentCard.innerText || '').toLowerCase();
                    if (agentCard && cardText.indexOf('cat / ptt / cw') >= 0 && !agentCard.querySelector('.hamlog-agent-mobile-note')) {
                      var note = document.createElement('p');
                      note.className = 'hamlog-agent-mobile-note';
                      note.textContent = 'Это статус панели CAT / PTT / CW сайта. Для приёма QSO из WSJT-X откройте встроенный приёмник телефона: «Ещё» → «HAMLOG Agent».';
                      note.style.cssText = 'margin:6px 0 0;color:inherit;font-size:12px;line-height:1.4';
                      agentCard.appendChild(note);
                    }
                  }
                };
                translateOnlineLabels();
                window.setTimeout(translateOnlineLabels, 500);
                if (!window.hamlogOnlineLabelObserver) {
                  window.hamlogOnlineLabelObserver = new MutationObserver(translateOnlineLabels);
                  window.hamlogOnlineLabelObserver.observe(document.body, {childList:true,subtree:true,characterData:true});
                }
                var onlineCss = document.getElementById('hamlog-online-mobile-layout');
                if (!onlineCss) {
                  onlineCss = document.createElement('style');
                  onlineCss.id = 'hamlog-online-mobile-layout';
                  document.head.appendChild(onlineCss);
                }
                onlineCss.textContent = `
                  @media (max-width:600px) {
                    .online-settings .control-group.col-3 { flex:0 0 100% !important; width:100% !important; max-width:100% !important; }
                    #draginputs td { vertical-align:top !important; }
                    #draginputs .hamlog-mobile-qso-field-label { display:block !important; width:100% !important; margin:0 0 3px !important; color:#526773 !important; font-size:11px !important; line-height:1.25 !important; font-weight:700 !important; white-space:normal !important; }
                    #draginputs td > input, #draginputs td > select, #draginputs td > textarea { min-height:42px !important; font-size:14px !important; }
                    #draginputs td > input.picker__input { display:block !important; position:static !important; visibility:visible !important; opacity:1 !important; height:42px !important; }
                    .hamlog-mobile-qso-save { display:flex !important; position:static !important; inset:auto !important; float:none !important; clear:both !important; transform:none !important; box-sizing:border-box !important; align-items:center !important; justify-content:center !important; width:100% !important; min-width:0 !important; max-width:100% !important; min-height:50px !important; margin:10px 0 6px !important; padding:10px 14px !important; border:0 !important; border-radius:12px !important; background:#00696b !important; color:#fff !important; font-size:15px !important; line-height:1.25 !important; font-weight:700 !important; text-align:center !important; white-space:normal !important; }
                    .hamlog-mobile-qso-clear { display:flex !important; position:static !important; inset:auto !important; float:none !important; clear:both !important; transform:none !important; box-sizing:border-box !important; align-items:center !important; justify-content:center !important; width:100% !important; min-width:0 !important; max-width:100% !important; min-height:44px !important; margin:7px 0 2px !important; padding:8px 12px !important; border:1px solid #cbd8dd !important; border-radius:10px !important; background:#f4f7f8 !important; color:#516773 !important; font-size:14px !important; line-height:1.25 !important; font-weight:600 !important; text-align:center !important; }
                    .hamlog-mobile-qso-save > * { position:static !important; float:none !important; inset:auto !important; transform:none !important; margin:0 !important; }
                    #draginputs #seq[readonly] { background:#eef3f5 !important; color:#5c707a !important; }
                    #lastqso .table-responsive, #lastqso .table-wrap { overflow-x:auto !important; -webkit-overflow-scrolling:touch; }
                    #qsos { min-width:760px !important; width:max-content !important; max-width:none !important; }
                    #qsos input, #qsos select { min-width:72px !important; font-size:13px !important; }
                    body.hamlog-mobile-log-card-view #qsos { display:none !important; }
                    #hamlog-mobile-qso-list { display:block; width:100%; min-width:0; margin:0 0 12px; }
                    .hamlog-mobile-qso-card { margin:0 0 9px; padding:12px; background:#fff; border:1px solid #dce5e8; border-radius:14px; box-shadow:0 2px 6px rgba(15,35,48,.08); }
                    .hamlog-mobile-qso-head { display:flex; justify-content:space-between; align-items:center; gap:8px; }
                    .hamlog-mobile-qso-call { color:#00696b; font-size:18px; font-weight:800; overflow-wrap:anywhere; }
                    .hamlog-mobile-qso-date { color:#58717d; font-size:12px; text-align:right; }
                    .hamlog-mobile-qso-meta { margin-top:7px; color:#243746; font-size:14px; font-weight:700; }
                    .hamlog-mobile-qso-reports { margin-top:4px; color:#58717d; font-size:12px; }
                    .hamlog-mobile-qso-extra { display:none; margin-top:8px; padding-top:8px; border-top:1px solid #e6edef; color:#405662; font-size:13px; line-height:1.55; overflow-wrap:anywhere; }
                    .hamlog-mobile-qso-card.expanded .hamlog-mobile-qso-extra { display:block; }
                    .hamlog-mobile-qso-actions { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:8px; margin-top:9px; }
                    .hamlog-mobile-qso-actions button { width:100% !important; min-width:0; min-height:42px; padding:7px 10px; border:1px solid #b9d3d8; border-radius:9px; background:#eff7f8; color:#005e60; font-weight:700; line-height:1.2; white-space:normal; overflow-wrap:anywhere; }
                    .hamlog-mobile-qso-actions button:first-child { background:#00696b; border-color:#00696b; color:#fff; }
                    #hamlog-mobile-qso-full-table { display:none; margin-top:8px; }
                  }
                  html.hamlog-mobile-dark-theme #draginputs .hamlog-mobile-qso-field-label { color:#c4d4db !important; }
                  html.hamlog-mobile-dark-theme #draginputs #seq[readonly] { background:#263740 !important; color:#c0d1d8 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-clear { border-color:#425861 !important; background:#22343c !important; color:#c0d1d8 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-card { background:#17262e !important; border-color:#344952 !important; color:#e9f1f4 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-call { color:#78d8ce !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-date,
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-reports,
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-extra { color:#c0d1d8 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-extra { border-top-color:#344952 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-actions button { background:#263d47 !important; border-color:#45616b !important; color:#c0f1ea !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-qso-actions button:first-child { background:#00696b !important; border-color:#0b807d !important; color:#fff !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix-scroll { border-color:#425861 !important; background:#17262e !important; scrollbar-color:#53b9b2 #263a43 !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix-scroll::-webkit-scrollbar-track { background:#263a43 !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix-scroll::-webkit-scrollbar-thumb { background:#53b9b2 !important; border-color:#263a43 !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix th:first-child, html.hamlog-mobile-dark-theme .dxcc-matrix td:first-child { background:#17262e !important; color:#e6eef1 !important; box-shadow:3px 0 6px rgba(0,0,0,.35) !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix thead th:first-child { background:#263d47 !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix thead tr:first-child th[colspan] { background:#263d47 !important; color:#e2f1f3 !important; border-bottom-color:#425861 !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix thead tr:nth-child(2) th { background:#1d3038 !important; color:#dce8eb !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix thead th[scope=colgroup], html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(2), html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(5), html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(8), html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(11), html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(13), html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(16), html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(19), html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(22), html.hamlog-mobile-dark-theme .dxcc-matrix tbody td:nth-child(25) { border-left-color:#425861 !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix tbody tr:nth-child(even) td:first-child { background:#1d3038 !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix tbody td.hamlog-matrix-empty { background:#22343c !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix tbody tr:nth-child(even) td.hamlog-matrix-empty { background:#293d46 !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix .dxcc-mark.hamlog-matrix-confirmed { background:#0b8c83 !important; color:#fff !important; }
                  html.hamlog-mobile-dark-theme .dxcc-matrix .dxcc-mark.hamlog-matrix-worked { background:#f0bc46 !important; color:#2a2107 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-matrix-scroll-hint { border-color:#425861 !important; background:#22343c !important; color:#d0e0e5 !important; }
                  html.hamlog-mobile-dark-theme .settings-wwpass-table tbody tr { border-color:#425861 !important; background:#17262e !important; color:#e6eef1 !important; }
                  html.hamlog-mobile-dark-theme .settings-wwpass-table td[data-label]::before, html.hamlog-mobile-dark-theme .settings-wwpass-table th[data-label]::before { color:#a8bdc7 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-table-scroll, html.hamlog-mobile-dark-theme .hamlog-mobile-team-table-scroll { border-color:#425861 !important; background:#17262e !important; scrollbar-color:#53b9b2 #263a43 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-table-scroll::-webkit-scrollbar-track, html.hamlog-mobile-dark-theme .hamlog-mobile-team-table-scroll::-webkit-scrollbar-track { background:#263a43 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-table-scroll::-webkit-scrollbar-thumb, html.hamlog-mobile-dark-theme .hamlog-mobile-team-table-scroll::-webkit-scrollbar-thumb { background:#53b9b2 !important; border-color:#263a43 !important; }
                  html.hamlog-mobile-dark-theme .hamlog-mobile-table-hint, html.hamlog-mobile-dark-theme .hamlog-mobile-team-table-hint { border-color:#425861 !important; background:#22343c !important; color:#d0e0e5 !important; }
                `;
                if (/\/account\/(?:dxcc|waz)\.php$/i.test(location.pathname)) {
                  var enhanceMatrix = function() {
                    var tables = Array.from(document.querySelectorAll('table.dxcc-matrix'));
                    tables.forEach(function(table) {
                      var wrapper = table.closest('.dxcc-matrix-scroll') || table.parentElement;
                      if (!wrapper) return;
                      wrapper.classList.add('dxcc-matrix-scroll');
                      wrapper.setAttribute('role', 'region');
                      wrapper.setAttribute('aria-label', 'Таблица статистики по диапазонам и видам связи');
                      wrapper.setAttribute('tabindex', '0');
                      if (!wrapper.previousElementSibling || !wrapper.previousElementSibling.classList.contains('hamlog-matrix-scroll-hint')) {
                        var hint = document.createElement('div');
                        hint.className = 'hamlog-matrix-scroll-hint';
                        hint.textContent = 'Листайте таблицу вправо, чтобы увидеть остальные диапазоны и виды связи.';
                        wrapper.parentElement.insertBefore(hint, wrapper);
                      }
                      table.querySelectorAll('tbody td').forEach(function(cell) {
                        var mark = cell.querySelector('.dxcc-mark');
                        if (mark) {
                          var value = (mark.innerText || mark.textContent || '').trim().toUpperCase();
                          mark.classList.toggle('hamlog-matrix-confirmed', value === 'C');
                          mark.classList.toggle('hamlog-matrix-worked', value === 'W');
                        } else if (!(cell.innerText || cell.textContent || '').replace(/[\s\u00a0]/g, '')) {
                          cell.classList.add('hamlog-matrix-empty');
                        }
                      });
                    });
                    if (/\/account\/waz\.php$/i.test(location.pathname)) {
                      var headingMap = {
                        'statistics of waz (cq zones)': 'Статистика WAZ (зоны CQ)',
                        'cq zones by band and mode': 'Зоны CQ по диапазонам и видам связи',
                        'waz awards and plaques': 'Дипломы и плакетки WAZ'
                      };
                      Array.from(document.querySelectorAll('h1,h2,h3,h4,.card-title,.card-header')).forEach(function(el) {
                        var key = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                        if (headingMap[key]) el.textContent = headingMap[key];
                      });
                    }
                  };
                  enhanceMatrix();
                  window.setTimeout(enhanceMatrix, 700);
                  window.setTimeout(enhanceMatrix, 1800);
                }
                if (/\/account\/settings\.php$/i.test(location.pathname)) {
                  var commentInput = document.querySelector('input[name="wwpass_comment"]');
                  var wwTable = commentInput && commentInput.closest('table');
                  if (wwTable) {
                    wwTable.classList.add('settings-wwpass-table');
                    if (wwTable.parentElement) wwTable.parentElement.classList.add('settings-wwpass-mobile-wrap');
                    var labels = Array.from(wwTable.querySelectorAll('thead th,thead td')).map(function(cell) {
                      return (cell.innerText || cell.textContent || '').replace(/\s+/g, ' ').trim();
                    });
                    wwTable.querySelectorAll('tbody tr').forEach(function(row) {
                      Array.from(row.cells).forEach(function(cell, index) {
                        if (labels[index]) cell.setAttribute('data-label', labels[index]);
                      });
                    });
                  }
                }
                if (/\/account\/support\.php$/i.test(location.pathname)) {
                  var supportForm = document.getElementById('support-form');
                  if (supportForm) {
                    var supportText = document.getElementById('support-message');
                    if (supportText && !supportText.dataset.hamlogFocusAssist) {
                      supportText.dataset.hamlogFocusAssist = '1';
                      supportText.addEventListener('focus', function() {
                        window.setTimeout(function() { supportText.scrollIntoView({block:'center',behavior:'smooth'}); }, 350);
                      });
                    }
                    var replaceText = function(root, replacements) {
                      var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
                      var nodes = [], node;
                      while ((node = walker.nextNode())) nodes.push(node);
                      nodes.forEach(function(textNode) {
                        var current = (textNode.nodeValue || '').trim();
                        if (replacements[current]) textNode.nodeValue = textNode.nodeValue.replace(current, replacements[current]);
                      });
                    };
                    replaceText(supportForm, {
                      'Contact support':'Связаться с поддержкой', 'Subject':'Тема', 'Images':'Вложения',
                      'Attach screenshots or other files (optional).':'При необходимости приложите скриншоты или другие файлы.',
                      'SEND TO SUPPORT':'Отправить в поддержку'
                    });
                    var submit = supportForm.querySelector('button[type=submit],input[type=submit]');
                    if (submit) submit.classList.add('support-submit');
                  }
                }
                if (/\/account\/api\.php$/i.test(location.pathname)) {
                  var apiTranslations = {
                    'Applications':'Приложения',
                    'No applications registered yet. Register your application to get a client ID and secret.':'Приложения ещё не зарегистрированы. Регистрация выдаёт идентификатор клиента и секрет для входа через HAMLOG.',
                    'OpenID Connect configuration':'Настройки OpenID Connect', 'Issuer URL':'Адрес издателя', 'Discovery URL':'Адрес конфигурации',
                    'Authorization endpoint':'Адрес авторизации', 'Token endpoint':'Адрес выдачи токена', 'UserInfo endpoint':'Адрес профиля пользователя',
                    'JWKS endpoint':'Адрес открытых ключей', 'Register your application':'Зарегистрировать приложение'
                  };
                  var apiRoot = document.querySelector('main') || document.body;
                  var apiWalker = document.createTreeWalker(apiRoot, NodeFilter.SHOW_TEXT);
                  var apiNodes = [], apiNode;
                  while ((apiNode = apiWalker.nextNode())) apiNodes.push(apiNode);
                  apiNodes.forEach(function(textNode) {
                    var value = (textNode.nodeValue || '').trim();
                    if (apiTranslations[value]) textNode.nodeValue = textNode.nodeValue.replace(value, apiTranslations[value]);
                  });
                }
                var quickQsoLabels = {
                  seq:'Номер записи (автоматически)', date:'Дата QSO (UTC)', time:'Время QSO (UTC)', cals:'Позывной корреспондента', wkd:'Статус связи',
                  band:'Диапазон', mode:'Режим', freq:'Частота, кГц', rsts:'RST отправлен', rstr:'RST получен',
                  name:'Имя корреспондента', qth:'QTH корреспондента', state:'Область корреспондента', county:'Район корреспондента', loc:'Локатор корреспондента', comment:'Заметка к QSO'
                };
                Object.keys(quickQsoLabels).forEach(function(id) {
                  var field = document.getElementById(id);
                  if (!field || !document.getElementById('draginputs')?.contains(field)) return;
                  field.setAttribute('aria-label', quickQsoLabels[id]);
                  if (field.type === 'hidden' || field.parentElement.querySelector('[data-hamlog-qso-label="' + id + '"]')) return;
                  var fieldLabel = document.createElement('label');
                  fieldLabel.className = 'hamlog-mobile-qso-field-label';
                  fieldLabel.setAttribute('data-hamlog-qso-label', id);
                  fieldLabel.htmlFor = id;
                  fieldLabel.textContent = quickQsoLabels[id];
                  field.parentElement.insertBefore(fieldLabel, field);
                });
                var sequenceField = document.getElementById('seq');
                if (sequenceField && document.getElementById('draginputs')?.contains(sequenceField)) {
                  sequenceField.readOnly = true;
                  sequenceField.setAttribute('aria-readonly', 'true');
                  sequenceField.setAttribute('title', 'Номер записи назначается журналом HAMLOG автоматически');
                  sequenceField.setAttribute('inputmode', 'none');
                }
                var labelOnlineRows = function() {
                  var table = document.getElementById('qsos');
                  if (!table) return;
                  var headers = Array.from(table.querySelectorAll('thead th,thead td')).map(function(cell) {
                    return (cell.innerText || cell.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  });
                  var isOutboundLog = /\/outboundqsl\.php$/i.test(location.pathname);
                  var column = function(pattern, fallback) {
                    var index = headers.findIndex(function(header) { return pattern.test(header); });
                    return index >= 0 ? index : fallback;
                  };
                  var columns = {
                    sequence: column(/^(?:#|№|seq|номер)/, isOutboundLog ? -1 : 0),
                    date: column(/^(?:date|дата)/, isOutboundLog ? 2 : 1),
                    time: column(/^(?:time|время)/, isOutboundLog ? 3 : 2),
                    call: column(/^(?:call|callsign|позывной|корреспондент)/, isOutboundLog ? 0 : 3),
                    status: column(/^(?:wkd|status|статус)/, isOutboundLog ? -1 : 4),
                    band: column(/^(?:band|диапазон)/, isOutboundLog ? 4 : 5),
                    frequency: column(/^(?:freq|frequency|частота)/, isOutboundLog ? -1 : 6),
                    mode: column(/^(?:mode|модуляция|режим)/, isOutboundLog ? 5 : 7),
                    sent: column(/^(?:rsts|rst\s*s|rst sent|переданный рапорт)/, isOutboundLog ? 6 : 8),
                    received: column(/^(?:rstr|rst\s*r|rst received|полученный рапорт)/, isOutboundLog ? 7 : 9),
                    name: column(/^(?:name|имя)/, isOutboundLog ? 8 : 10),
                    qth: column(/^(?:qth|город|место)/, isOutboundLog ? 9 : 11),
                    state: column(/^(?:state|штат|область)/, isOutboundLog ? 10 : 12),
                    county: column(/^(?:county|район)/, isOutboundLog ? 11 : 13),
                    locator: column(/^(?:loc|locator|локатор)/, isOutboundLog ? 12 : 14),
                    comment: column(/^(?:comment|заметка)/, isOutboundLog ? -1 : 15),
                    hqsl: column(/^hqsl/, -1),
                    confirmation: column(/^(?:cfm|подтверждение)/, -1),
                    edit: column(/^(?:edit|редактировать)/, -1)
                  };
                  var holder = document.getElementById('hamlog-mobile-qso-list');
                  if (!holder) {
                    holder = document.createElement('section');
                    holder.id = 'hamlog-mobile-qso-list';
                    var tableParent = table.parentElement;
                    tableParent.insertBefore(holder, table);
                  }
                  var rows = Array.from(table.querySelectorAll('tbody tr'));
                  holder.innerHTML = '';
                  document.body.classList.add('hamlog-mobile-log-card-view');
                  var heading = document.createElement('div');
                  heading.style.cssText = 'display:flex;align-items:center;justify-content:space-between;gap:8px;margin:8px 0';
                  var title = document.createElement('strong');
                  title.textContent = isOutboundLog ? 'Журнал позывного' : 'Последние QSO'; title.style.cssText = 'font-size:18px;color:#123047';
                  var count = document.createElement('span');
                  count.textContent = rows.length + ' записей'; count.style.cssText = 'font-size:12px;color:#58717d';
                  heading.appendChild(title); heading.appendChild(count); holder.appendChild(heading);
                  var search = document.createElement('input');
                  search.type = 'search'; search.placeholder = 'Найти позывной в журнале';
                  search.setAttribute('aria-label', 'Найти позывной в журнале');
                  search.style.cssText = 'width:100%;min-height:44px;margin:0 0 10px;padding:8px 12px;border:1px solid #b9cbd3;border-radius:10px;background:#fff;font-size:15px';
                  holder.appendChild(search);
                  var fullToggle = document.createElement('button');
                  fullToggle.type = 'button'; fullToggle.textContent = 'Показать полную таблицу';
                  fullToggle.style.cssText = 'width:100%;min-height:44px;margin:0 0 12px;padding:8px 12px;border:1px solid #b9d3d8;border-radius:10px;background:#eff7f8;color:#005e60;font-weight:700';
                  fullToggle.addEventListener('click', function() {
                    var shown = !document.body.classList.toggle('hamlog-mobile-log-card-view');
                    fullToggle.textContent = shown ? 'Скрыть полную таблицу' : 'Показать полную таблицу';
                    if (shown) table.scrollIntoView({block:'nearest',behavior:'smooth'});
                  });
                  holder.appendChild(fullToggle);
                  var cards = [];
                  var val = function(cells, index) {
                    var cell = cells[index]; if (!cell) return '';
                    var field = cell.querySelector('input,select,textarea');
                    return ((field ? field.value : cell.innerText) || '').trim();
                  };
                  rows.forEach(function(row) {
                    var cells = Array.from(row.cells);
                    var call = val(cells, columns.call);
                    var date = val(cells, columns.date);
                    var time = val(cells, columns.time);
                    var card = document.createElement('article');
                    card.className = 'hamlog-mobile-qso-card';
                    card.dataset.search = [call, date, time, val(cells, columns.band), val(cells, columns.frequency), val(cells, columns.mode), val(cells, columns.name), val(cells, columns.qth), val(cells, columns.state), val(cells, columns.county), val(cells, columns.locator), val(cells, columns.comment)].join(' ').toLowerCase();
                    var cardHead = document.createElement('div'); cardHead.className = 'hamlog-mobile-qso-head';
                    var callLabel = document.createElement('span'); callLabel.className = 'hamlog-mobile-qso-call'; callLabel.textContent = call || 'Без позывного';
                    var localizedDate = date.replace(/^(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s+(\d{1,2}),\s*(\d{2,4})$/i, function(_, month, day, year) {
                      var months = {jan:'янв',feb:'фев',mar:'мар',apr:'апр',may:'мая',jun:'июн',jul:'июл',aug:'авг',sep:'сен',oct:'окт',nov:'ноя',dec:'дек'};
                      return day + ' ' + months[month.toLowerCase()] + ' ' + (year.length === 2 ? '20' + year : year);
                    });
                    var dateLabel = document.createElement('span'); dateLabel.className = 'hamlog-mobile-qso-date'; dateLabel.textContent = [localizedDate,time].filter(Boolean).join(' · ');
                    cardHead.appendChild(callLabel); cardHead.appendChild(dateLabel); card.appendChild(cardHead);
                    var meta = document.createElement('div'); meta.className = 'hamlog-mobile-qso-meta';
                    meta.textContent = [val(cells,columns.band),val(cells,columns.frequency) ? val(cells,columns.frequency)+' MHz' : '',val(cells,columns.mode)].filter(Boolean).join(' · ');
                    card.appendChild(meta);
                    var reports = document.createElement('div'); reports.className = 'hamlog-mobile-qso-reports';
                    var sent = val(cells,columns.sent), received = val(cells,columns.received);
                    if (sent || received) { reports.textContent = 'RST: ' + (sent || '—') + ' / ' + (received || '—'); card.appendChild(reports); }
                    var extra = document.createElement('div'); extra.className = 'hamlog-mobile-qso-extra';
                    [['№',columns.sequence],['Статус',columns.status],['Имя',columns.name],['QTH',columns.qth],['Область',columns.state],['Район',columns.county],['Локатор',columns.locator],['Заметка',columns.comment],['HQSL',columns.hqsl],['Подтверждение',columns.confirmation]].forEach(function(pair) {
                      if (pair[1] < 0) return;
                      var value = val(cells,pair[1]); if (!value) return;
                      var line = document.createElement('div'); line.textContent = pair[0] + ': ' + value; extra.appendChild(line);
                    });
                    card.appendChild(extra);
                    var actions = document.createElement('div'); actions.className = 'hamlog-mobile-qso-actions';
                    var more = document.createElement('button'); more.type = 'button'; more.textContent = 'Все данные';
                    more.setAttribute('aria-expanded','false');
                    more.addEventListener('click', function() { var expanded=card.classList.toggle('expanded'); more.textContent=expanded?'Скрыть':'Все данные'; more.setAttribute('aria-expanded',String(expanded)); });
                    actions.appendChild(more);
                    var addAction = function(control, label, forceLabel) {
                      if (!control) return;
                      var rawLabel = (control.innerText || control.textContent || control.getAttribute('aria-label') || control.title || '').replace(/\s+/g, ' ').trim();
                      var action = document.createElement('button'); action.type='button'; action.textContent=!forceLabel && rawLabel && !/^info$/i.test(rawLabel) ? rawLabel : label;
                      action.setAttribute('aria-label', label + ' · ' + (call || ''));
                      action.addEventListener('click', function() { control.click(); }); actions.appendChild(action);
                    };
                    var callCell = cells[columns.call];
                    if (callCell) addAction(callCell.querySelector('button.outboundqsl-callinfo,[title="Info"],button'), 'Сведения', true);
                    [[columns.hqsl,'HQSL'],[columns.confirmation,'Подтверждение'],[columns.edit,'Редактировать']].forEach(function(pair) {
                      var cell = cells[pair[0]];
                      if (cell) Array.from(cell.querySelectorAll('a,button,input[type="button"],input[type="submit"]')).forEach(function(control) { addAction(control, pair[1]); });
                    });
                    card.appendChild(actions); holder.appendChild(card); cards.push(card);
                  });
                  search.addEventListener('input', function() {
                    var query=search.value.trim().toLowerCase();
                    cards.forEach(function(card) { card.style.display=!query||card.dataset.search.indexOf(query)>=0?'block':'none'; });
                  });
                };
                var initializeOnlineRows = function() {
                  labelOnlineRows();
                  var tbody = document.querySelector('#qsos tbody');
                  if (tbody && !window.hamlogOnlineRowsObserver) {
                    window.hamlogOnlineRowsObserver = new MutationObserver(labelOnlineRows);
                    window.hamlogOnlineRowsObserver.observe(tbody, {childList:true});
                    if (window.hamlogOnlineDocumentObserver) {
                      window.hamlogOnlineDocumentObserver.disconnect();
                      window.hamlogOnlineDocumentObserver = null;
                    }
                  }
                };
                initializeOnlineRows();
                window.setTimeout(initializeOnlineRows, 500);
                window.setTimeout(initializeOnlineRows, 1500);
                window.setTimeout(initializeOnlineRows, 3000);
                if (!document.querySelector('#qsos tbody') && !window.hamlogOnlineDocumentObserver) {
                  window.hamlogOnlineDocumentObserver = new MutationObserver(initializeOnlineRows);
                  window.hamlogOnlineDocumentObserver.observe(document.body, {childList:true,subtree:true});
                }
              }
                if (/\/account\/onlinedigi\.php$/i.test(location.pathname)) {
                var digiCss = document.getElementById('hamlog-digi-mobile-layout');
                if (!digiCss) {
                  digiCss = document.createElement('style');
                  digiCss.id = 'hamlog-digi-mobile-layout';
                  document.head.appendChild(digiCss);
                }
                digiCss.textContent = `
                  html, body { min-width:0 !important; width:100% !important; max-width:100% !important; overflow-x:hidden !important; }
                  body .container, body .container-fluid { width:100% !important; max-width:100% !important; padding-left:8px !important; padding-right:8px !important; }
                  body .row { display:flex !important; flex-wrap:wrap !important; margin-left:0 !important; margin-right:0 !important; }
                  body .row > [class*="col-"] { flex:0 0 100% !important; width:100% !important; max-width:100% !important; padding-left:4px !important; padding-right:4px !important; }
                  body .row.d-flex > .flex-fill { flex:0 0 100% !important; width:100% !important; min-width:0 !important; }
                  body .onlinedigi-settings { width:100% !important; max-width:100% !important; min-width:0 !important; }
                  body .card, body .card-body, body .table-responsive { min-width:0 !important; max-width:100% !important; }
                  body .table-responsive, body .table-wrapper { overflow-x:auto !important; -webkit-overflow-scrolling:touch; }
                  body .message-section { width:calc(100vw - 32px) !important; max-width:calc(100vw - 32px) !important; min-width:0 !important; overflow:hidden !important; }
                  body .message-window, body #output, body #outputrx { width:100% !important; max-width:100% !important; min-width:0 !important; overflow-x:auto !important; -webkit-overflow-scrolling:touch; }
                  body .message-section table { width:max-content !important; min-width:488px !important; max-width:none !important; }
                  #audioPermissionModal { position:fixed !important; inset:0 !important; display:flex !important; align-items:center !important; justify-content:center !important; width:100vw !important; height:100vh !important; height:100dvh !important; max-width:100vw !important; overflow-y:auto !important; z-index:20000 !important; padding:max(12px,env(safe-area-inset-top)) 12px max(12px,env(safe-area-inset-bottom)) !important; }
                  #audioPermissionModal .modal-dialog { display:block !important; width:100% !important; max-width:520px !important; height:auto !important; min-height:0 !important; max-height:calc(100vh - 32px) !important; max-height:calc(100dvh - 32px) !important; margin:auto !important; }
                  #audioPermissionModal .modal-content { display:block !important; height:auto !important; min-height:0 !important; max-height:calc(100vh - 32px) !important; max-height:calc(100dvh - 32px) !important; overflow:hidden !important; }
                  #audioPermissionModal .modal-body { display:block !important; flex:none !important; height:auto !important; min-height:0 !important; max-height:calc(100vh - 160px) !important; max-height:calc(100dvh - 160px) !important; overflow-y:auto !important; }
                  #audioPermissionModal button, #audioPermissionModal [role=button] { min-height:44px !important; max-width:100% !important; white-space:normal !important; }
                  canvas, img, video { max-width:100% !important; }
                `;
              } else if (/\/account\/agent\.php$/i.test(location.pathname)) {
                var authAction = Array.from(document.querySelectorAll('button,a,[role="button"]')).find(function(el) {
                  return /авторизовать\s+hamlog\s+agent/i.test((el.innerText || el.textContent || '').trim());
                });
                if (authAction && !document.getElementById('hamlog-mobile-agent-auth-help')) {
                  var authNote = document.createElement('p');
                  authNote.id = 'hamlog-mobile-agent-auth-help';
                  authNote.textContent = 'Это подтверждение доступа для HAMLOG Agent. Нажмите кнопку ниже; после выдачи ключ вернётся в приложение и сохранится защищённо на телефоне.';
                  authNote.style.cssText = 'margin:12px 0;padding:0 12px;color:inherit;font-size:14px;line-height:1.5';
                  authAction.parentElement.insertBefore(authNote, authAction);
                }
              }
              var progressForm = Array.from(document.forms).find(function(form) {
                return /показать мой прогресс|show my progress/i.test(form.innerText || '');
              });
              if (progressForm && !progressForm.querySelector('#hamlog-callsign-hint')) {
                var callsign = progressForm.querySelector('input:not([type="hidden"]):not([type="submit"])');
                if (callsign) {
                  var hint = document.createElement('p');
                  hint.id = 'hamlog-callsign-hint';
                  hint.textContent = 'Введите позывной, чтобы посмотреть прогресс по дипломам.';
                  hint.style.cssText = 'margin:6px 0 12px;color:#eef3f6;font-size:14px;line-height:1.4;text-align:left';
                  var wrapper = callsign.closest('.form-group,.md-form,.input-group') || callsign;
                  wrapper.insertAdjacentElement('afterend', hint);
                }
              }
            })();
        """.trimIndent()
    }
}
