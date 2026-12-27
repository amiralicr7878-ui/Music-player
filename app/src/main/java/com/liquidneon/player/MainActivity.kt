package com.liquidneon.player

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebSettings
import android.widget.Toast
import android.graphics.Color
import android.widget.FrameLayout
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference

object WebViewHolder {
    private var reference: WeakReference<WebView>? = null
    fun attach(view: WebView) { reference = WeakReference(view) }
    fun detach(view: WebView) { if (reference?.get() === view) reference = null }
    fun dispatch(action: String, value: Long? = null) {
        val view = reference?.get() ?: return
        val arg = value?.toString() ?: "null"
        view.post { view.evaluateJavascript("window.onNativeMediaAction && window.onNativeMediaAction('$action', $arg);", null) }
    }
}

class AndroidMediaBridge(private val activity: Activity) {
    @JavascriptInterface
    fun updateState(json: String) { PlaybackService.start(activity.applicationContext, json) }

    @JavascriptInterface
    fun getAudioFiles(): String {
        val result = JSONArray()
        if (!hasAudioPermission(activity)) return result.toString()
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATE_ADDED)
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sort = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        try {
            activity.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection, selection, null, sort)?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durationCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val addedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                    result.put(JSONObject().apply {
                        put("id", "media-$id")
                        put("title", c.getString(titleCol) ?: "آهنگ بدون نام")
                        put("artist", c.getString(artistCol)?.takeUnless { it == "<unknown>" } ?: "خواننده ناشناس")
                        put("album", c.getString(albumCol)?.takeUnless { it == "<unknown>" } ?: "Local Audio")
                        put("duration", (c.getLong(durationCol) / 1000L).coerceAtLeast(1L))
                        put("addedAt", c.getLong(addedCol) * 1000L)
                        put("fileUrl", uri.toString())
                    })
                }
            }
        } catch (_: Exception) { return JSONArray().toString() }
        return result.toString()
    }

    companion object {
        private fun hasAudioPermission(context: Activity): Boolean {
            val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
            return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
    }
}

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val fileRequestCode = 701
    private val audioPermissionRequestCode = 702
    private var statusBarInsetPx = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSystemBars()
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(8, 10, 20)) }
        webView = WebView(this)
        webView.setBackgroundColor(Color.rgb(8, 10, 20))
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        webView.addJavascriptInterface(AndroidMediaBridge(this), "AndroidMediaBridge")
        WebViewHolder.attach(webView)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                applyNowPlayingHeaderInset()
                requestAudioPermissionIfNeeded()
                if (hasAudioPermission()) runAutoScan()
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return request?.url?.scheme !in listOf("https", "http", "file", "content", "blob", "data")
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                // GET_CONTENT with an audio MIME type opens the system Audio picker
                // directly instead of leaving the user on an empty generic Recents view.
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                return try {
                    startActivityForResult(Intent.createChooser(intent, "انتخاب آهنگ"), fileRequestCode)
                    true
                } catch (_: Exception) {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = null
                    Toast.makeText(this@MainActivity, "انتخاب فایل صوتی ممکن نیست", Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }
        root.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            statusBarInsetPx = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            // Let the HTML wallpaper paint behind the transparent status bar.
            // Shift only the app's normal-flow content down within its own background.
            val params = webView.layoutParams as FrameLayout.LayoutParams
            params.setMargins(0, 0, 0, bars.bottom)
            webView.layoutParams = params
            applyNowPlayingHeaderInset()
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
        if (savedInstanceState == null) webView.loadUrl("file:///android_asset/index.html") else webView.restoreState(savedInstanceState)
    }

    private fun applyNowPlayingHeaderInset() {
        if (!::webView.isInitialized) return
        // Translate only the Now Playing header; do not alter appShell or page layout.
        val inset = statusBarInsetPx + (8 * resources.displayMetrics.density).toInt()
        webView.post {
            webView.evaluateJavascript(
                "(function(){var s=document.getElementById('nativeNowPlayingInset');if(!s){s=document.createElement('style');s.id='nativeNowPlayingInset';document.head.appendChild(s);}s.textContent='#nowPlayingOverlay.open #npTopHeader{translate:0 " + inset + "px;}';})();",
                null
            )
        }
    }

    private fun configureSystemBars() {
        // Keep the status bar transparent so the HTML app wallpaper remains visible behind it.
        // Only the Now Playing header is visually offset; the app shell is untouched.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.rgb(8, 10, 20)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun audioPermissionName() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    private fun hasAudioPermission() = ContextCompat.checkSelfPermission(this, audioPermissionName()) == PackageManager.PERMISSION_GRANTED

    private fun requestAudioPermissionIfNeeded() {
        if (!hasAudioPermission() && !isFinishing) ActivityCompat.requestPermissions(this, arrayOf(audioPermissionName()), audioPermissionRequestCode)
    }

    private fun runAutoScan() {
        if (!::webView.isInitialized || !hasAudioPermission()) return
        val script = """(function retryAutoScan(){
          try {
            if (window.applyAutoScannedTracks && window.AndroidMediaBridge) {
              var tracks = JSON.parse(window.AndroidMediaBridge.getAudioFiles() || '[]');
              window.applyAutoScannedTracks(tracks);
            } else { setTimeout(retryAutoScan, 350); }
          } catch (e) { console.error('Native audio scan failed', e); }
        })();"""
        webView.postDelayed({ if (!isFinishing && ::webView.isInitialized) webView.evaluateJavascript(script, null) }, 500)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == audioPermissionRequestCode) {
            if (hasAudioPermission()) runAutoScan()
            else Toast.makeText(this, "برای پیدا کردن خودکار آهنگ‌ها، اجازهٔ دسترسی به فایل‌های صوتی لازم است.", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == fileRequestCode) {
            val result = if (resultCode == RESULT_OK && data != null) {
                val clip = data.clipData
                when {
                    clip != null -> Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                    data.data != null -> arrayOf(data.data!!)
                    else -> null
                }
            } else null
            if (result != null && data?.data != null) {
                try { contentResolver.takePersistableUriPermission(data.data!!, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            }
            fileCallback?.onReceiveValue(result)
            fileCallback = null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) { webView.saveState(outState); super.onSaveInstanceState(outState) }
    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() { if (webView.canGoBack()) webView.goBack() else super.onBackPressed() }
    override fun onDestroy() {
        fileCallback?.onReceiveValue(null)
        WebViewHolder.detach(webView)
        webView.destroy()
        super.onDestroy()
    }
}
