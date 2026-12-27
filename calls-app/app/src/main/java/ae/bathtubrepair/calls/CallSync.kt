package ae.bathtubrepair.calls

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CallLog
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Sends missed calls to the CRM. Privacy: only calls that came after the phone was connected, only missed ones,
 * and answered or outgoing calls only when they are with a number whose missed call was already sent.
 * Every other call stays on the phone. Calls on a SIM that is switched off in the app are never sent.
 */
object CallSync {
    const val HOST = "https://bathtubrepair.ae"
    private const val API = "$HOST/wp-json/brg/v1/fcalls/"
    private const val PREFS = "calls"

    fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun connected(c: Context) = !prefs(c).getString("key", "").isNullOrEmpty()
    fun allowed(c: Context) = listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE)
        .all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    class Reply(val code: Int, val body: JSONObject)

    /** A request from the app's own screen. */
    fun app(c: Context, path: String, body: JSONObject): Reply {
        val key = prefs(c).getString("key", "") ?: ""
        if (key.isEmpty()) return Reply(401, JSONObject())
        val r = post("app/$path", body, key)
        if (r.code == 401) disconnect(c)
        if (path == "data" && r.code == 200) { Cache.save(c, r.body); Notify.arm(c) }
        return r
    }

    /** SIM slots whose missed calls go to the CRM. */
    fun simOn(c: Context, slot: Int) = slot == 0 || !prefs(c).getBoolean("sim_off_$slot", false)

    private fun post(path: String, body: JSONObject, key: String?): Reply {
        val con = URL(API + path).openConnection() as HttpURLConnection
        try {
            con.requestMethod = "POST"
            con.connectTimeout = 15_000
            con.readTimeout = 25_000
            con.instanceFollowRedirects = false
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json")
            con.setRequestProperty("User-Agent", "BRGCalls/${BuildConfig.VERSION_NAME}")
            if (key != null) con.setRequestProperty("X-BRG-Device", key)
            con.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = con.responseCode
            val text = (if (code < 400) con.inputStream else con.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return Reply(code, try { JSONObject(text) } catch (e: Exception) { JSONObject() })
        } finally {
            con.disconnect()
        }
    }

    /** Returns null when connected, or the message to show. Runs on a background thread. */
    fun pair(c: Context, code: String): String? {
        return try {
            val r = post("pair", JSONObject().put("code", code).put("name", android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + android.os.Build.MODEL), null)
            val key = r.body.optString("key")
            if (r.code == 200 && key.length == 64) {
                prefs(c).edit().clear().putString("key", key).putLong("from", System.currentTimeMillis()).apply()
                null
            } else r.body.optString("message").ifEmpty { "The CRM did not answer properly (${r.code}). Try again in a minute." }
        } catch (e: Exception) {
            "No connection to the CRM. Check the internet and try again."
        }
    }

    fun disconnect(c: Context) {
        prefs(c).edit().clear().apply()
        Cache.clear(c)
        (c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).cancelAll()
    }

    /** Reads new calls and sends them. True = finished, false = try again later. */
    @Synchronized
    fun sync(c: Context): Boolean {
        val p = prefs(c)
        val key = p.getString("key", "") ?: ""
        if (key.isEmpty() || !allowed(c)) return true
        val from = p.getLong("from", System.currentTimeMillis())
        val watch = (p.getStringSet("watch", emptySet()) ?: emptySet()).toMutableSet()
        val events = JSONArray()
        var newest = from
        var missed = 0
        var more = false
        val sims = Phone.sims(c)
        val alerts = mutableSetOf<String>()
        c.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.PHONE_ACCOUNT_ID),
            "${CallLog.Calls.DATE} > ?", arrayOf(from.toString()), "${CallLog.Calls.DATE} ASC"
        )?.use { q ->
            while (q.moveToNext()) {
                if (events.length() >= 50) { more = true; break }
                val number = q.getString(1) ?: ""
                val type = q.getInt(2)
                val at = q.getLong(3)
                newest = maxOf(newest, at)
                val tail = number.filter { it.isDigit() }.takeLast(9)
                if (tail.length < 7) continue // hidden numbers and short codes
                val kind = when {
                    type == CallLog.Calls.MISSED_TYPE || type == CallLog.Calls.REJECTED_TYPE ->
                        if (simOn(c, Phone.slotOf(sims, q.getString(5)))) "missed" else continue
                    (type == CallLog.Calls.OUTGOING_TYPE || type == CallLog.Calls.INCOMING_TYPE) && q.getLong(4) > 0 && tail in watch -> "spoke"
                    else -> continue
                }
                if (kind == "missed") { watch.add(tail); missed++; if (type == CallLog.Calls.MISSED_TYPE && System.currentTimeMillis() - at < 3_600_000) alerts.add(number) } else { watch.remove(tail); alerts.removeAll { Cache.tail(it) == tail } }
                events.put(JSONObject().put("uid", "${q.getLong(0)}-$at").put("type", kind).put("phone", number).put("at", at))
            }
        } ?: return true
        if (events.length() == 0) {
            p.edit().putLong("from", newest).apply()
            return true
        }
        val r = try { post("events", JSONObject().put("events", events), key) } catch (e: Exception) { return false }
        if (r.code == 401) { // disconnected in the CRM
            disconnect(c)
            return true
        }
        if (r.code != 200) return false
        p.edit().putLong("from", newest).putStringSet("watch", watch.toList().takeLast(300).toSet())
            .putInt("sent", p.getInt("sent", 0) + missed).putLong("sent_at", System.currentTimeMillis()).apply()
        alerts.forEach { Notify.missed(c, it) }
        return if (more) sync(c) else true
    }

    private fun job(c: Context, id: Int) = JobInfo.Builder(id, ComponentName(c, SyncJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

    /** A few seconds after a call ends, once Android has written it in the call log. */
    fun soon(c: Context) {
        if (!connected(c)) return
        (c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler)
            .schedule(job(c, 1).setMinimumLatency(4_000).setOverrideDeadline(20_000).build())
    }

    /** Safety net, also after a restart: looks for unsent missed calls about every 15 minutes. */
    fun regular(c: Context) {
        if (!connected(c)) return
        val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if (js.getPendingJob(2) == null) js.schedule(job(c, 2).setPeriodic(15 * 60_000L).setPersisted(true).build())
    }
}

class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "call-sync") {
            val ok = try { CallSync.sync(applicationContext) } catch (e: Exception) { false }
            try {
                if (CallSync.connected(applicationContext)) {
                    if (Cache.age(applicationContext) > 3 * 3_600_000L) CallSync.app(applicationContext, "data", JSONObject())
                    else if (params.jobId == 2) Notify.arm(applicationContext)
                }
            } catch (e: Exception) { /* no internet: next time */ }
            jobFinished(params, !ok)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}

class CallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = i.getStringExtra(TelephonyManager.EXTRA_STATE)
        @Suppress("DEPRECATION")
        val number = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: ""
        if (state == TelephonyManager.EXTRA_STATE_RINGING && number.isNotEmpty() && CallSync.connected(c) && !CallSync.prefs(c).getBoolean("no_caller", false)) Notify.ringing(c, number)
        if (state == TelephonyManager.EXTRA_STATE_IDLE) {
            Notify.ringingOver(c)
            CallSync.soon(c)
        }
    }
}
