package ae.bathtubrepair.calls

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * The screens are one local page (assets/app.html). It can't open any website or reach the internet itself:
 * everything goes through the small bridge below, and the CRM key never leaves the Kotlin side.
 */
class MainActivity : Activity() {

    private lateinit var web: WebView
    private var ready = false
    private var openNumber = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val frame = FrameLayout(this)
        frame.setBackgroundColor(getColor(R.color.page))
        web = WebView(this)
        web.setBackgroundColor(getColor(R.color.page))
        frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        frame.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout() or android.view.WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                android.view.WindowInsets.CONSUMED
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                @Suppress("DEPRECATION")
                insets.consumeSystemWindowInsets()
            }
        }
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            textZoom = 100
            setSupportZoom(false)
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest) = true
            override fun onPageFinished(view: WebView, url: String) { ready = true; if (openNumber.isNotEmpty()) event("open") }
        }
        web.addJavascriptInterface(Bridge(), "Native")
        openNumber = intent?.getStringExtra("number") ?: ""
        web.loadUrl("file:///android_asset/app.html")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openNumber = intent.getStringExtra("number") ?: ""
        if (openNumber.isNotEmpty()) event("open")
    }

    override fun onResume() {
        super.onResume()
        CallSync.regular(this)
        event("resume")
        thread { try { CallSync.sync(applicationContext) } catch (e: Exception) { } ; runOnUiThread { event("synced") } }
    }

    override fun onPause() {
        super.onPause()
        event("pause")
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.onBack?onBack():false") { if (it != "true") finish() }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        event("perms")
    }

    private fun event(name: String) {
        if (ready && !isDestroyed) web.evaluateJavascript("window.onNative&&onNative(${JSONObject.quote(name)})", null)
    }

    private fun answer(id: Int, code: Int, body: JSONObject) = runOnUiThread {
        if (!isDestroyed) web.evaluateJavascript("onReply($id,$code,${JSONObject.quote(body.toString())})", null)
    }

    private fun go(i: Intent): Boolean = try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }

    private inner class Bridge {
        private val ctx get() = this@MainActivity

        @JavascriptInterface
        fun state(): String {
            val p = CallSync.prefs(ctx)
            val sims = JSONArray()
            Phone.sims(ctx).forEach { sims.put(JSONObject().put("slot", it.slot).put("label", it.label).put("on", CallSync.simOn(ctx, it.slot))) }
            return JSONObject().put("connected", CallSync.connected(ctx)).put("calls", CallSync.allowed(ctx)).put("dial", Phone.has(ctx, Manifest.permission.CALL_PHONE))
                .put("contacts", Phone.has(ctx, Manifest.permission.READ_CONTACTS)).put("notify", Notify.allowed(ctx))
                .put("battery", (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName))
                .put("caller", !p.getBoolean("no_caller", false)).put("sims", sims).put("version", BuildConfig.VERSION_NAME).put("build", BuildConfig.VERSION_CODE).toString()
        }

        @JavascriptInterface
        fun calls(days: Int): String = try { Phone.calls(ctx, days.coerceIn(1, 120)).toString() } catch (e: Exception) { "[]" }

        @JavascriptInterface
        fun contacts(): String = try { Phone.contacts(ctx).toString() } catch (e: Exception) { "[]" }

        @JavascriptInterface
        fun saved(): String = (if (CallSync.connected(ctx)) Cache.load(ctx) else null)?.toString() ?: ""

        @JavascriptInterface
        fun opened(): String { val n = openNumber; openNumber = ""; return n }

        @JavascriptInterface
        fun dial(number: String, slot: Int): Boolean = Phone.dial(ctx, number, slot)

        @JavascriptInterface
        fun set(name: String, on: Boolean) {
            val key = when (name) { "caller" -> "no_caller"; "sim1" -> "sim_off_1"; "sim2" -> "sim_off_2"; else -> return }
            CallSync.prefs(ctx).edit().putBoolean(key, !on).apply()
        }

        @JavascriptInterface
        fun api(id: Int, path: String, body: String) {
            thread {
                val r = try {
                    if (!Regex("[a-z-]{2,30}").matches(path)) CallSync.Reply(400, JSONObject())
                    else CallSync.app(applicationContext, path, JSONObject(body))
                } catch (e: Exception) { CallSync.Reply(0, JSONObject().put("message", "No connection to the CRM. Check the internet.")) }
                answer(id, r.code, r.body)
            }
        }

        @JavascriptInterface
        fun pair(id: Int, code: String) {
            thread {
                val err = CallSync.pair(applicationContext, code)
                if (err == null) CallSync.regular(applicationContext)
                answer(id, if (err == null) 200 else 400, JSONObject().put("message", err ?: ""))
            }
        }

        @JavascriptInterface
        fun disconnect() = CallSync.disconnect(ctx)

        @JavascriptInterface
        fun ask(what: String) = runOnUiThread {
            val l = when (what) {
                "calls" -> listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE) +
                    (if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList())
                "contacts" -> listOf(Manifest.permission.READ_CONTACTS)
                "notify" -> if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
                else -> emptyList()
            }
            if (l.isNotEmpty()) requestPermissions(l.toTypedArray(), 1)
        }

        @JavascriptInterface
        fun settings(which: String) = runOnUiThread {
            if (which == "battery") go(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            else go(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            Unit
        }

        @JavascriptInterface
        fun copy(text: String) = runOnUiThread {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("BRG Calls", text))
        }

        /** Opens another app. The person presses Send there. */
        @JavascriptInterface
        fun open(kind: String, value: String, text: String): Boolean {
            val n = value.filter { it.isDigit() || it == '+' }
            return when (kind) {
                "wa" -> go(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/${n.filter { it.isDigit() }}?text=${Uri.encode(text)}")))
                "sms" -> go(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", n, null)).putExtra("sms_body", text))
                "contact" -> go(Intent(Intent.ACTION_INSERT_OR_EDIT).setType(android.provider.ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                    .putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, n).putExtra(android.provider.ContactsContract.Intents.Insert.NAME, text))
                "web" -> (value.startsWith("${CallSync.HOST}/") || value.startsWith("https://github.com/markpintojones-cpu/")) && go(Intent(Intent.ACTION_VIEW, Uri.parse(value)))
                else -> false
            }
        }
    }
}
