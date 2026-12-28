package ae.bathtubrepair.merge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The link between this office phone and the CRM. It only receives two numbers to join, and reports how the call goes. */
object Line {
    private const val API = BuildConfig.HOST + "/wp-json/brg/v1/c2c/line/"
    fun prefs(c: Context) = c.getSharedPreferences("line", Context.MODE_PRIVATE)
    fun connected(c: Context) = !prefs(c).getString("key", "").isNullOrEmpty()
    fun on(c: Context) = connected(c) && prefs(c).getBoolean("on", true)
    @Volatile var state = "Starting"
    @Volatile var changed: (() -> Unit)? = null

    class Reply(val code: Int, val body: JSONObject)

    fun post(path: String, body: JSONObject, key: String?): Reply {
        val con = URL(API + path).openConnection() as HttpURLConnection
        try {
            con.requestMethod = "POST"
            con.connectTimeout = 10_000
            con.readTimeout = 15_000
            con.instanceFollowRedirects = false
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json")
            con.setRequestProperty("User-Agent", "BRGMerge/${BuildConfig.VERSION_NAME}")
            if (key != null) con.setRequestProperty("X-BRG-Line", key)
            con.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = con.responseCode
            val text = (if (code < 400) con.inputStream else con.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return Reply(code, try { JSONObject(text) } catch (e: Exception) { JSONObject() })
        } finally { con.disconnect() }
    }

    fun flag(url: String): String {
        val con = URL(url + "?t=" + System.currentTimeMillis()).openConnection() as HttpURLConnection
        try {
            con.connectTimeout = 8_000
            con.readTimeout = 8_000
            con.useCaches = false
            con.instanceFollowRedirects = false
            if (con.responseCode != 200) return "missing"
            return con.inputStream.bufferedReader().use { it.readText() }.trim().take(20)
        } finally { con.disconnect() }
    }

    /** Null when connected, or the message to show. */
    fun pair(c: Context, code: String): String? = try {
        val r = post("pair", JSONObject().put("code", code).put("name", Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL), null)
        val key = r.body.optString("key")
        val flag = r.body.optString("flag")
        if (r.code == 200 && key.length == 64 && flag.startsWith(BuildConfig.HOST + "/")) {
            prefs(c).edit().putString("key", key).putString("flag", flag).putBoolean("on", true).apply()
            null
        } else r.body.optString("message").ifEmpty { "The CRM did not answer properly (${r.code}). Try again in a minute." }
    } catch (e: Exception) { "No connection to the CRM. Check the internet and try again." }

    fun forget(c: Context) { prefs(c).edit().clear().apply() }

    fun ready(c: Context) = c.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER)

    fun run(c: Context) {
        val i = Intent(c, LineService::class.java)
        if (on(c) && ready(c)) try { c.startForegroundService(i) } catch (e: Exception) { state = "Open this app once to go online" }
        else c.stopService(i)
    }

    @SuppressLint("MissingPermission")
    fun account(c: Context): PhoneAccountHandle? = try {
        if (c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) null
        else (c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).callCapablePhoneAccounts.getOrNull(prefs(c).getInt("sim", 0))
    } catch (e: SecurityException) { null }
}

/** Keeps the phone reachable while "Take calls for the team" is on. */
class LineService : Service() {
    @Volatile private var alive = false
    private val main = Handler(Looper.getMainLooper())
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("line", "Taking calls for the team", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "line").setSmallIcon(R.drawable.ic_note).setContentTitle("Taking calls for the team").setContentText("Keep this phone charging and online").setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL) else startForeground(2, n)
        } catch (e: Exception) { Line.state = "Open this app once to go online"; stopSelf(); return START_NOT_STICKY }
        if (!alive) {
            alive = true
            @SuppressLint("WakelockTimeout") // on purpose: the phone has to hear the team while its screen is off
            lock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "brg:line").apply { acquire() }
            thread(name = "line") { loop() }
        }
        return START_STICKY
    }

    override fun onDestroy() { alive = false; lock?.let { if (it.isHeld) it.release() }; Line.state = "Off"; Line.changed?.invoke(); super.onDestroy() }

    private fun show(s: String) { if (Line.state != s) { Line.state = s; Log.i("BRGLine", s); main.post { Line.changed?.invoke() } } }
    private fun <T> onMain(f: () -> T): T? {
        var r: T? = null
        val l = CountDownLatch(1)
        main.post { try { r = f() } finally { l.countDown() } }
        l.await(5, TimeUnit.SECONDS)
        return r
    }

    private fun loop() {
        var seen = ""
        var beat = 0L
        var bad = 0
        while (alive) {
            try {
                val p = Line.prefs(this)
                val key = p.getString("key", "") ?: ""
                if (key.isEmpty()) break
                val now = SystemClock.elapsedRealtime()
                val flag = Line.flag(p.getString("flag", "") ?: "")
                var r: Line.Reply? = null
                if (flag != seen) {
                    r = Line.post("next", JSONObject(), key)
                    if (r.code == 200) { seen = flag; beat = now }
                } else if (now - beat > 60_000) {
                    r = Line.post("status", JSONObject().put("id", 0), key)
                    if (r.code == 200) beat = now
                }
                if (r != null && r.code == 401) { Line.forget(this); show("Disconnected in the CRM"); break }
                bad = 0
                show("Online")
                val id = r?.body?.optInt("id") ?: 0
                if (id > 0) handle(key, id, r!!.body)
            } catch (e: Exception) { if (++bad >= 3) show("No internet. Trying again") }
            Thread.sleep(if (bad > 5) 8_000 else 2_500)
        }
        if (alive) main.post { stopSelf() }
    }

    /** One team call, from request to hang-up. */
    private fun handle(key: String, id: Int, b: JSONObject) {
        Log.i("BRGLine", "request $id")
        val why = onMain {
            when {
                !Line.ready(this) -> "BRG Merge is not the phone app on the office phone."
                CallService.lines.isNotEmpty() || Bridge.running -> "The office phone is on another call. Try again in a minute."
                else -> { Bridge.start(applicationContext, b.optString("one"), b.optString("two"), Line.account(this), b.optString("label")); null }
            }
        }
        if (why != null) { send(key, id, "failed", why, 0); return }
        var quiet = SystemClock.elapsedRealtime()
        while (alive) {
            val step = when (Bridge.step) {
                Bridge.Step.RING1 -> "agent"; Bridge.Step.RING2 -> "client"; Bridge.Step.MERGING -> "merging"; Bridge.Step.JOINED -> "connected"
                Bridge.Step.FAILED -> "failed"; else -> "ended"
            }
            val last = step == "ended" || step == "failed"
            val r = send(key, id, step, if (step == "failed") Bridge.reason else "", Bridge.talked())
            if (last) { onMain { Bridge.hangUpOurs() }; Log.i("BRGLine", "finished $id $step ${Bridge.reason} ${Bridge.talked()}s"); return }
            if (r) quiet = SystemClock.elapsedRealtime()
            // The technician pressed End in the app.
            if (ended) { ended = false; onMain { Bridge.stop() }; continue }
            // No contact with the CRM for a while: the two people keep talking, hanging up by phone still works.
            if (SystemClock.elapsedRealtime() - quiet > 30_000) show("In a call, CRM not reachable") else show("In a call for the team")
            Thread.sleep(2_000)
        }
    }

    private var ended = false
    private fun send(key: String, id: Int, step: String, info: String, secs: Int): Boolean {
        val tries = if (step == "ended" || step == "failed") 5 else 1
        repeat(tries) { n ->
            try {
                val r = Line.post("status", JSONObject().put("id", id).put("step", step).put("info", info).put("secs", secs), key)
                if (r.code == 200) { ended = r.body.optBoolean("end"); return true }
            } catch (e: Exception) { /* again below */ }
            if (n < tries - 1) Thread.sleep(2_000)
        }
        return false
    }
}
