package ae.bathtubrepair.crm

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.graphics.drawable.IconCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * BRG CRM for Android: the CRM web app in a full-screen WebView, plus what a browser tab can't do well on a phone:
 * camera photos for job files, voice notes, location, PDF downloads, sharing, and WhatsApp / phone links.
 * The server address is saved on the phone, so the same app works with the PC in the office and later the live server.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var server: String = ""
    private var currentUrl: String = ""

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraUri: Uri? = null
    private var pendingGeo: Pair<String, GeolocationPermissions.Callback>? = null
    private var pendingMedia: PermissionRequest? = null

    private val prefs by lazy { getSharedPreferences("brg", Context.MODE_PRIVATE) }

    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = fileCallback ?: return@registerForActivityResult
        fileCallback = null
        var uris: Array<Uri>? = null
        if (res.resultCode == RESULT_OK) {
            val data = res.data
            uris = when {
                data?.clipData != null -> Array(data.clipData!!.itemCount) { data.clipData!!.getItemAt(it).uri }
                data?.data != null -> arrayOf(data.data!!)
                cameraUri != null -> arrayOf(cameraUri!!)
                else -> null
            }
        }
        cb.onReceiveValue(uris)
        cameraUri = null
    }

    private val askGeo = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val p = pendingGeo ?: return@registerForActivityResult
        pendingGeo = null
        p.second.invoke(p.first, r.values.any { it }, false)
    }

    private val askMedia = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        val req = pendingMedia ?: return@registerForActivityResult
        pendingMedia = null
        grantMedia(req)
    }

    private var pendingDuty: Triple<String, String, Int>? = null
    private val askDuty = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        val d = pendingDuty ?: return@registerForActivityResult
        pendingDuty = null
        if (DutyService.hasLocation(this)) DutyService.start(this, d.first, d.second, d.third)
        else toast("Location is off for this app, so the office only sees you while the app is open.")
    }

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (fileCallback != null) openChooser(cameraAllowed = ok, captureOnly = pendingCaptureOnly, multiple = pendingMultiple, accept = pendingAccept)
    }
    private var pendingCaptureOnly = false
    private var pendingMultiple = false
    private var pendingAccept: Array<String> = arrayOf()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Screenshots and screen recording are blocked unless the CRM says this login may take them (office staff).
        if (prefs.getBoolean("secure", true)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        web = WebView(this)
        web.layoutParams = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // The page sits in a frame that keeps it clear of the status bar, the navigation bar and the keyboard
        // (Android 15 draws apps edge to edge, and a WebView ignores its own padding).
        val frame = android.widget.FrameLayout(this)
        frame.setBackgroundColor(0xFFFFFFFF.toInt())
        frame.addView(web)
        setContentView(frame)
        ViewCompat.setOnApplyWindowInsetsListener(frame) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        androidx.core.view.WindowCompat.getInsetsController(window, frame).isAppearanceLightStatusBars = true
        window.decorView.setBackgroundColor(0xFFFFFFFF.toInt())

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setGeolocationEnabled(true)
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = false
            textZoom = 100 // the CRM sizes its own text; the phone's font-size setting would break its layout
            setSupportZoom(false)
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "$userAgentString BRGCRMApp/${BuildConfig.VERSION_NAME}"
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "BRGApp")
        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, ua, disposition, mime, _ -> download(url, ua, disposition, mime) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack() && !currentUrl.startsWith("file:")) web.goBack() else finish()
            }
        })

        addShortcut()
        server = prefs.getString("server", null) ?: BuildConfig.DEFAULT_SERVER
        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else if (intent?.action == ACTION_CHANGE_SERVER || server.isEmpty()) showSetup() else openCrm()
        if (savedInstanceState == null && intent?.action == ACTION_DUTY_SETTING) web.post { dutySetting() }
        Updater.check(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_CHANGE_SERVER) showSetup()
        if (intent.action == ACTION_DUTY_SETTING) dutySetting()
    }

    /** Long-press shortcut "Location sharing": ask again (it starts at the next check-in or when the app reloads). */
    private fun dutySetting() {
        val on = prefs.getBoolean("duty_on", false)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Location sharing")
            .setMessage(if (on) "Your location is being shared because you are checked in. It stops when you check out." else "Share your location with the office while you are checked in?")
            .setPositiveButton(if (on) "Stop now" else "Turn on") { _, _ ->
                if (on) { DutyService.stop(this); prefs.edit().putString("duty_consent", "no").apply() }
                else { prefs.edit().putString("duty_consent", "").apply(); if (!currentUrl.startsWith("file:")) web.reload() }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        Updater.check(this)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    /* ---------- pages ---------- */

    private fun crmUrl() = server.trimEnd('/') + "/crm/"

    private fun openCrm() = web.loadUrl(crmUrl())

    private fun showSetup() {
        val q = Uri.encode(server)
        web.loadUrl("file:///android_asset/setup.html?server=$q&v=${Uri.encode(BuildConfig.VERSION_NAME)}")
    }

    private fun showOffline(reason: String) {
        web.loadUrl("file:///android_asset/offline.html?server=${Uri.encode(server)}&why=${Uri.encode(reason)}")
    }

    private fun isOurs(uri: Uri): Boolean {
        val s = Uri.parse(server)
        return uri.scheme in listOf("http", "https") && uri.host.equals(s.host, true) && (uri.port == s.port)
    }

    /* ---------- links ---------- */

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
            val uri = req.url
            if (uri.scheme == "file") return false
            if (isOurs(uri)) return false
            openOutside(uri)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            currentUrl = url
        }

        override fun onPageFinished(view: WebView, url: String) {
            currentUrl = url
            if (!url.startsWith("file:")) view.evaluateJavascript(SHIM, null)
        }

        override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
            if (req.isForMainFrame && !req.url.toString().startsWith("file:")) {
                showOffline(err.description?.toString() ?: "Could not connect")
            }
        }
    }

    private fun openOutside(uri: Uri) {
        val intent = when (uri.scheme) {
            "tel" -> Intent(Intent.ACTION_DIAL, uri)
            "intent" -> try { Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME) } catch (e: Exception) { null }
            else -> Intent(Intent.ACTION_VIEW, uri)
        } ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("No app on this phone can open this link")
        }
    }

    /* ---------- camera, files, microphone, location ---------- */

    private inner class Chrome : WebChromeClient() {
        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = cb
            pendingCaptureOnly = params.isCaptureEnabled
            pendingMultiple = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
            pendingAccept = params.acceptTypes.filter { it.isNotBlank() }.toTypedArray()
            val wantsImage = pendingAccept.isEmpty() || pendingAccept.any { it.startsWith("image") || it == "*/*" }
            if (wantsImage && !granted(Manifest.permission.CAMERA)) askCamera.launch(Manifest.permission.CAMERA)
            else openChooser(wantsImage && granted(Manifest.permission.CAMERA), pendingCaptureOnly, pendingMultiple, pendingAccept)
            return true
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) {
            if (granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                cb.invoke(origin, true, false)
            } else {
                pendingGeo = origin to cb
                askGeo.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        }

        override fun onPermissionRequest(req: PermissionRequest) {
            if (!isOurs(req.origin)) { req.deny(); return }
            val need = mutableListOf<String>()
            if (req.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) && !granted(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
            if (req.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) && !granted(Manifest.permission.CAMERA)) need += Manifest.permission.CAMERA
            if (need.isEmpty()) grantMedia(req) else { pendingMedia = req; askMedia.launch(need.toTypedArray()) }
        }
    }

    private fun grantMedia(req: PermissionRequest) {
        val ok = req.resources.filter {
            (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE && granted(Manifest.permission.RECORD_AUDIO)) ||
                (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE && granted(Manifest.permission.CAMERA))
        }
        if (ok.isEmpty()) req.deny() else req.grant(ok.toTypedArray())
    }

    private fun openChooser(cameraAllowed: Boolean, captureOnly: Boolean, multiple: Boolean, accept: Array<String>) {
        var camera: Intent? = null
        if (cameraAllowed) {
            try {
                val dir = File(cacheDir, "camera").apply { mkdirs() }
                val f = File(dir, "photo-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".jpg")
                cameraUri = FileProvider.getUriForFile(this, "$packageName.files", f)
                camera = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, cameraUri)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                camera = null
            }
        }
        val cam: Intent? = camera
        val intent: Intent = if (captureOnly && cam != null) cam else {
            val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(if (accept.size == 1) accept[0] else "*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            if (accept.size > 1) pick.putExtra(Intent.EXTRA_MIME_TYPES, accept)
            val chooser = Intent.createChooser(pick, "Choose a file")
            if (cam != null) chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf<android.os.Parcelable>(cam))
            chooser
        }
        try {
            pickFiles.launch(intent)
        } catch (e: ActivityNotFoundException) {
            fileCallback?.onReceiveValue(null)
            fileCallback = null
            toast("No app found to pick files")
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    /* ---------- downloads (PDF invoices, exports) ---------- */

    private fun download(url: String, ua: String, disposition: String?, mime: String?) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            // Files the CRM makes in the page (e.g. an exported chat): read them in the page and hand them to the app.
            web.evaluateJavascript(
                "(async()=>{try{const b=await (await fetch('${url.replace("'", "\\'")}')).blob();const r=new FileReader();" +
                    "r.onload=()=>BRGApp.saveFile(window.__brgName||'download',b.type||'application/octet-stream',String(r.result).split(',')[1]);" +
                    "r.readAsDataURL(b);}catch(e){BRGApp.toast('Could not save the file');}})()", null
            )
            return
        }
        val name = URLUtil.guessFileName(url, disposition, mime)
        try {
            val req = DownloadManager.Request(Uri.parse(url))
                .setMimeType(mime)
                .addRequestHeader("User-Agent", ua)
                .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                .setTitle(name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("Downloading $name")
        } catch (e: Exception) {
            openOutside(Uri.parse(url))
        }
    }

    private fun saveBase64(name: String, mime: String, b64: String) {
        try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val safe = name.replace(Regex("[^\\w.\\- ]"), "_").ifBlank { "download" }
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safe)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw Exception("no space")
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            } else {
                val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), safe)
                f.writeBytes(bytes)
            }
            toast("Saved to Downloads: $safe")
        } catch (e: Exception) {
            toast("Could not save the file")
        }
    }

    /* ---------- JavaScript bridge ---------- */

    private inner class Bridge {
        @JavascriptInterface
        fun saveServer(url: String) = runOnUiThread {
            if (!currentUrl.startsWith("file:")) return@runOnUiThread // only the app's own setup page may change it
            var u = url.trim()
            if (u.isEmpty()) return@runOnUiThread
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
            u = u.trimEnd('/').removeSuffix("/crm").trimEnd('/')
            server = u
            prefs.edit().putString("server", u).apply()
            openCrm()
        }

        @JavascriptInterface
        fun retry() = runOnUiThread { if (currentUrl.startsWith("file:")) openCrm() }

        @JavascriptInterface
        fun changeServer() = runOnUiThread { showSetup() }

        @JavascriptInterface
        fun share(title: String, text: String, url: String) = runOnUiThread {
            val body = listOf(text, url).filter { it.isNotBlank() }.joinToString("\n")
            val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body).putExtra(Intent.EXTRA_SUBJECT, title)
            startActivity(Intent.createChooser(i, "Share"))
        }

        @JavascriptInterface
        fun saveFile(name: String, mime: String, b64: String) = runOnUiThread { saveBase64(name, mime, b64) }

        @JavascriptInterface
        fun toast(msg: String) = runOnUiThread { this@MainActivity.toast(msg) }

        /** Called by the CRM when the person checks in (and on every app start while checked in, with a fresh key). */
        @JavascriptInterface
        fun startDuty(trackUrl: String, nonce: String, minutes: String) = runOnUiThread {
            val page = Uri.parse(currentUrl)
            val target = Uri.parse(trackUrl)
            if (!isOurs(page) || !isOurs(target) || nonce.isBlank()) return@runOnUiThread
            beginDuty(trackUrl, nonce, minutes.toIntOrNull() ?: 2)
        }

        /** Called by the CRM at check-out. */
        @JavascriptInterface
        fun stopDuty() = runOnUiThread {
            if (prefs.getBoolean("duty_on", false)) DutyService.stop(this@MainActivity)
        }

        @JavascriptInterface
        fun version(): String = BuildConfig.VERSION_NAME

        /** Called by the CRM after sign-in: true for technicians and drivers (no screenshots), false for the office. */
        @JavascriptInterface
        fun setSecure(on: Boolean) = runOnUiThread {
            if (!isOurs(Uri.parse(currentUrl))) return@runOnUiThread
            prefs.edit().putBoolean("secure", on).apply()
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /* On-duty location: explained clearly before the first use (Google Play requires this), then asks Android. */
    private fun beginDuty(url: String, nonce: String, minutes: Int) {
        when (prefs.getString("duty_consent", "")) {
            "no" -> return
            "yes" -> requestDutyPermissions(url, nonce, minutes)
            else -> androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Share your location while on duty?")
                .setMessage("While you are checked in, BRG CRM sends your location to the office every few minutes, also when the phone is locked or you use other apps (for example Google Maps). The office sees it on the live map to plan jobs and pick-ups.\n\nIt stops when you check out. A notification shows whenever it is on, and you can stop it from there.")
                .setPositiveButton("Allow") { _, _ ->
                    prefs.edit().putString("duty_consent", "yes").apply()
                    requestDutyPermissions(url, nonce, minutes)
                }
                .setNegativeButton("Not now") { _, _ ->
                    prefs.edit().putString("duty_consent", "no").apply()
                    toast("OK. The office only sees your location while the app is open. To change this, press and hold the app icon and choose Location sharing.")
                }
                .setCancelable(false)
                .show()
        }
    }

    private fun requestDutyPermissions(url: String, nonce: String, minutes: Int) {
        val need = mutableListOf<String>()
        if (!DutyService.hasLocation(this)) { need += Manifest.permission.ACCESS_FINE_LOCATION; need += Manifest.permission.ACCESS_COARSE_LOCATION }
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isEmpty()) DutyService.start(this, url, nonce, minutes)
        else { pendingDuty = Triple(url, nonce, minutes); askDuty.launch(need.toTypedArray()) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun addShortcut() {
        try {
            val s = ShortcutInfoCompat.Builder(this, "server")
                .setShortLabel("Server address")
                .setLongLabel("Change server address")
                .setIcon(IconCompat.createWithResource(this, R.drawable.ic_settings))
                .setIntent(Intent(this, MainActivity::class.java).setAction(ACTION_CHANGE_SERVER))
                .build()
            val d = ShortcutInfoCompat.Builder(this, "duty")
                .setShortLabel("Location sharing")
                .setLongLabel("Location sharing while on duty")
                .setIcon(IconCompat.createWithResource(this, R.drawable.ic_settings))
                .setIntent(Intent(this, MainActivity::class.java).setAction(ACTION_DUTY_SETTING))
                .build()
            ShortcutManagerCompat.setDynamicShortcuts(this, listOf(s, d))
        } catch (e: Exception) { /* launcher without shortcuts */ }
    }

    companion object {
        const val ACTION_CHANGE_SERVER = "ae.bathtubrepair.crm.CHANGE_SERVER"
        const val ACTION_DUTY_SETTING = "ae.bathtubrepair.crm.DUTY_SETTING"

        /** Added to CRM pages: share sheet, file names for in-page downloads, and a flag so the CRM knows it is in the app. */
        private const val SHIM = """(function(){if(window.__brgShim)return;window.__brgShim=1;window.BRG_IN_APP=1;
if(!navigator.share){navigator.share=function(d){d=d||{};try{BRGApp.share(d.title||'',d.text||'',d.url||'');return Promise.resolve();}catch(e){return Promise.reject(e);}};}
navigator.canShare=navigator.canShare||function(d){return !(d&&d.files&&d.files.length);};
document.addEventListener('click',function(e){var a=e.target.closest&&e.target.closest('a[download]');if(a)window.__brgName=a.getAttribute('download')||'download';},true);
var oc=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){if(this.hasAttribute('download'))window.__brgName=this.getAttribute('download')||'download';return oc.apply(this,arguments);};
})();"""
    }
}
