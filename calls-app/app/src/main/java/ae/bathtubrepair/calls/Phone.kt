package ae.bathtubrepair.calls

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the phone knows: SIM cards, call history, contacts. Read only; nothing here goes to the internet. */
object Phone {
    fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    class Sim(val slot: Int, val sub: Int, val label: String, val handle: PhoneAccountHandle?)

    @android.annotation.SuppressLint("MissingPermission") // checked on the first line
    /** The active SIM cards, slot 1 and 2. */
    fun sims(c: Context): List<Sim> {
        if (!has(c, Manifest.permission.READ_PHONE_STATE)) return emptyList()
        return try {
            val sm = c.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
            val telecom = c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            val tm = c.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val handles = telecom.callCapablePhoneAccounts
            fun subOf(h: PhoneAccountHandle): Int = try {
                if (Build.VERSION.SDK_INT >= 30) tm.getSubscriptionId(h) else h.id.toIntOrNull() ?: -1
            } catch (e: Exception) { h.id.toIntOrNull() ?: -1 }
            (sm.activeSubscriptionInfoList ?: emptyList()).sortedBy { it.simSlotIndex }.map { s ->
                Sim(s.simSlotIndex + 1, s.subscriptionId, s.displayName?.toString() ?: s.carrierName?.toString() ?: "", handles.firstOrNull { subOf(it) == s.subscriptionId })
            }
        } catch (e: Exception) { emptyList() }
    }

    /** Call log account id -> SIM slot (0 = a SIM that is no longer in the phone). */
    fun slotOf(sims: List<Sim>, account: String?): Int {
        if (account.isNullOrEmpty()) return 0
        return sims.firstOrNull { it.handle?.id == account || it.sub.toString() == account }?.slot ?: 0
    }

    fun calls(c: Context, days: Int): JSONArray {
        val out = JSONArray()
        if (!has(c, Manifest.permission.READ_CALL_LOG)) return out
        val sims = sims(c)
        val from = System.currentTimeMillis() - days * 86_400_000L
        c.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.PHONE_ACCOUNT_ID),
            "${CallLog.Calls.DATE} > ?", arrayOf(from.toString()), "${CallLog.Calls.DATE} DESC"
        )?.use { q ->
            while (q.moveToNext() && out.length() < 3000) {
                val type = when (q.getInt(3)) {
                    CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "in"
                    CallLog.Calls.OUTGOING_TYPE -> "out"
                    CallLog.Calls.MISSED_TYPE -> "missed"
                    CallLog.Calls.REJECTED_TYPE -> "rejected"
                    CallLog.Calls.BLOCKED_TYPE -> "blocked"
                    else -> continue
                }
                out.put(JSONArray().put(q.getLong(0)).put(q.getString(1) ?: "").put(q.getString(2) ?: "").put(type).put(q.getLong(4)).put(q.getLong(5)).put(slotOf(sims, q.getString(6))))
            }
        }
        return out
    }

    fun contacts(c: Context): JSONArray {
        val out = JSONArray()
        if (!has(c, Manifest.permission.READ_CONTACTS)) return out
        c.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
        )?.use { q -> while (q.moveToNext() && out.length() < 8000) out.put(JSONArray().put(q.getString(0) ?: "").put(q.getString(1) ?: "")) }
        return out
    }

    @android.annotation.SuppressLint("MissingPermission") // checked before placeCall
    /** Rings the number from the chosen SIM (0 = let Android decide). Without permission it opens the keypad instead. */
    fun dial(c: Context, number: String, slot: Int): Boolean {
        val n = number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (n.isEmpty()) return false
        val uri = Uri.fromParts("tel", n, null)
        try {
            if (has(c, Manifest.permission.CALL_PHONE)) {
                val extras = Bundle()
                sims(c).firstOrNull { it.slot == slot }?.handle?.let { extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
                (c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).placeCall(uri, extras)
                return true
            }
        } catch (e: SecurityException) { /* the keypad below */ }
        return try { c.startActivity(Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }
    }
}

/** The CRM list kept on this phone, so names can be shown without asking the CRM about each number. Removed on disconnect. */
object Cache {
    private fun file(c: Context) = File(c.filesDir, "crm.json")
    fun save(c: Context, d: JSONObject) {
        val t = File(c.filesDir, "crm.tmp")
        t.writeText(d.toString())
        t.renameTo(file(c))
    }
    fun load(c: Context): JSONObject? = try { if (file(c).exists()) JSONObject(file(c).readText()) else null } catch (e: Exception) { null }
    fun age(c: Context) = System.currentTimeMillis() - file(c).lastModified()
    fun clear(c: Context) { file(c).delete() }

    /** The part that is the same for 050…, 00971 50…, +971 50… and landlines. The CRM and the screens do the same. */
    fun tail(n: String) = n.filter { it.isDigit() }.removePrefix("00").removePrefix("971").trimStart('0').takeLast(9)
    private fun find(a: JSONArray?, t: String): JSONArray? {
        if (a == null || t.length < 8) return null
        for (i in 0 until a.length()) { val r = a.optJSONArray(i) ?: continue; if (r.optString(0) == t) return r }
        return null
    }
    fun customer(d: JSONObject?, number: String) = find(d?.optJSONArray("customers"), tail(number))
    fun staff(d: JSONObject?, number: String) = find(d?.optJSONArray("staff"), tail(number))
    fun ignored(d: JSONObject?, number: String): Boolean {
        val a = d?.optJSONArray("ignored") ?: return false
        for (i in 0 until a.length()) if (a.optString(i) == tail(number)) return true
        return false
    }
}

object Notify {
    private const val CALLER = "caller"
    private const val REMIND = "remind"
    private const val MISSED = "missed"
    private const val CALLER_ID = 11

    private fun nm(c: Context): NotificationManager {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(REMIND) == null) {
            nm.createNotificationChannel(NotificationChannel(CALLER, "Who is calling", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); enableVibration(false) })
            nm.createNotificationChannel(NotificationChannel(REMIND, "Call reminders", NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(NotificationChannel(MISSED, "Missed calls", NotificationManager.IMPORTANCE_DEFAULT))
        }
        return nm
    }

    fun allowed(c: Context) = Build.VERSION.SDK_INT < 33 || Phone.has(c, Manifest.permission.POST_NOTIFICATIONS)

    private fun open(c: Context, number: String, code: Int) = PendingIntent.getActivity(
        c, code, Intent(c, MainActivity::class.java).setAction("open-$code").putExtra("number", number).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun post(c: Context, id: Int, channel: String, title: String, text: String, number: String, timeout: Long = 0) {
        if (!allowed(c)) return
        val b = android.app.Notification.Builder(c, channel).setSmallIcon(R.drawable.ic_note).setContentTitle(title).setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setColor(0xFF5B3CC4.toInt())
            .setVisibility(android.app.Notification.VISIBILITY_PRIVATE).setContentIntent(open(c, number, id))
        if (timeout > 0) b.setTimeoutAfter(timeout)
        nm(c).notify(id, b.build())
    }

    fun ringing(c: Context, number: String) {
        val r = Cache.customer(Cache.load(c), number) ?: return
        val job = r.optString(3)
        post(c, CALLER_ID, CALLER, "Calling: " + r.optString(1), if (job.isEmpty()) "Customer in your CRM, no job yet" else listOf(job, r.optString(5), r.optString(6)).filter { it.isNotEmpty() }.joinToString(" · "), number, 90_000)
    }

    fun ringingOver(c: Context) = nm(c).cancel(CALLER_ID)

    fun missed(c: Context, number: String) {
        val d = Cache.load(c)
        if (Cache.staff(d, number) != null || Cache.ignored(d, number)) return
        val r = Cache.customer(d, number)
        post(c, 1000 + Math.floorMod(Cache.tail(number).hashCode(), 90_000), MISSED, "Missed call: " + (r?.optString(1) ?: number), "Tap to call back or send a WhatsApp.", number)
    }

    /** Sets one alarm for each reminder from the CRM; removes alarms that are done or changed. */
    @Synchronized
    fun arm(c: Context) {
        val p = CallSync.prefs(c)
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        fun alarm(id: Int, make: Boolean): PendingIntent? = PendingIntent.getBroadcast(
            c, id, Intent(c, ReminderReceiver::class.java).setAction("remind").putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or if (make) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        )
        val old = p.getStringSet("alarms", emptySet()) ?: emptySet()
        val shown = p.getStringSet("shown", emptySet()) ?: emptySet()
        val now = mutableSetOf<String>()
        val a = Cache.load(c)?.optJSONArray("reminders") ?: JSONArray()
        for (i in 0 until a.length()) {
            val r = a.optJSONObject(i) ?: continue
            val id = r.optInt("id")
            now.add(id.toString())
            if (id.toString() in shown) continue
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(r.optLong("ts") * 1000, System.currentTimeMillis() + 1000), alarm(id, true)!!)
        }
        (old - now).forEach { s -> s.toIntOrNull()?.let { alarm(it, false)?.let { x -> am.cancel(x); x.cancel() } } }
        p.edit().putStringSet("alarms", now).putStringSet("shown", shown.intersect(now)).apply()
    }

    fun remind(c: Context, id: Int) {
        val a = Cache.load(c)?.optJSONArray("reminders") ?: return
        for (i in 0 until a.length()) {
            val r = a.optJSONObject(i) ?: continue
            if (r.optInt("id") != id) continue
            post(c, 200_000 + id, REMIND, "Call " + r.optString("name").ifEmpty { r.optString("phone") }, r.optString("note").ifEmpty { "You asked to be reminded to call now." }, r.optString("phone"))
            val p = CallSync.prefs(c)
            p.edit().putStringSet("shown", (p.getStringSet("shown", emptySet()) ?: emptySet()) + id.toString()).apply()
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = Notify.remind(c, i.getIntExtra("id", 0))
}
