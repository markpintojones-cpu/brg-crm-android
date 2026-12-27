package ae.bathtubrepair.merge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import android.telecom.InCallService
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.util.Log

/**
 * Joins two people in one normal conference call:
 * rings person 1; when they answer, rings person 2; when they answer, asks the operator to merge.
 * It only acts on the two calls it started itself. Any other call is left to the person holding the phone.
 */
object Bridge {
    enum class Step { IDLE, RING1, RING2, MERGING, JOINED, DONE, FAILED }

    var step = Step.IDLE; private set
    var message = ""; private set
    val log = ArrayList<String>()
    var changed: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var one = ""
    private var two = ""
    private var account: PhoneAccountHandle? = null
    private var c1: Call? = null
    private var c2: Call? = null
    private var conf: Call? = null
    private var tries = 0
    private var started = 0L

    val running get() = step in listOf(Step.RING1, Step.RING2, Step.MERGING, Step.JOINED)
    private fun same(a: String, b: String) = a.filter { it.isDigit() }.takeLast(8).let { it.isNotEmpty() && it == b.filter { c -> c.isDigit() }.takeLast(8) }
    fun numberOf(c: Call?) = c?.details?.handle?.schemeSpecificPart ?: ""

    private fun say(s: Step, m: String) {
        step = s
        message = m
        val t = (SystemClock.elapsedRealtime() - started) / 1000
        log.add("${t}s  $m")
        Log.i("BRGMerge", "$s: $m")
        changed?.invoke()
    }

    fun start(c: Context, first: String, second: String, h: PhoneAccountHandle?) {
        if (running || CallService.calls.isNotEmpty()) return
        one = first; two = second; account = h
        c1 = null; c2 = null; conf = null; tries = 0
        log.clear(); started = SystemClock.elapsedRealtime()
        say(Step.RING1, "Ringing person 1")
        if (!place(c, one)) say(Step.FAILED, "The call could not be started")
        else later(20_000, Step.RING1) { if (c1 == null) say(Step.FAILED, "The call to person 1 did not start") }
    }

    @SuppressLint("MissingPermission") // the main phone app may place calls; a refusal is caught
    private fun place(c: Context, n: String): Boolean = try {
        val x = Bundle()
        account?.let { x.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
        (c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).placeCall(Uri.fromParts("tel", n, null), x)
        true
    } catch (e: SecurityException) { false }

    private fun later(ms: Long, only: Step, f: () -> Unit) { val run = started; main.postDelayed({ if (run == started && step == only) f() }, ms) }

    fun added(s: CallService, c: Call) {
        if (!running) return
        if (c.details.hasProperty(Call.Details.PROPERTY_CONFERENCE)) {
            if (step == Step.MERGING || step == Step.JOINED) { conf = c; check(s) }
            return
        }
        if (c.details.callDirection == Call.Details.DIRECTION_INCOMING) return
        if (step == Step.RING1 && c1 == null && same(numberOf(c), one)) c1 = c
        else if (step == Step.RING2 && c2 == null && same(numberOf(c), two)) c2 = c
        check(s)
    }

    @Suppress("DEPRECATION")
    fun check(s: CallService) {
        when (step) {
            Step.RING1 -> if (c1?.state == Call.STATE_ACTIVE) {
                say(Step.RING2, "Person 1 answered. Ringing person 2")
                // A short pause, so person 1 hears that the call is connected.
                later(1500, Step.RING2) { if (!place(s, two)) fail(s, "Person 2 could not be called") }
                later(25_000, Step.RING2) { if (c2 == null) fail(s, "The call to person 2 did not start") }
            }
            Step.RING2 -> if (c2?.state == Call.STATE_ACTIVE) {
                say(Step.MERGING, "Person 2 answered. Merging")
                later(700, Step.MERGING) { merge(s) }
            }
            Step.MERGING -> {
                val k = conf
                if (k != null && k.state == Call.STATE_ACTIVE && k.children.size >= 2) {
                    say(Step.JOINED, "Merged. Both people can talk")
                    s.setMuted(true) // the room around this phone stays out of the call
                }
            }
            else -> {}
        }
    }

    /** The phone tells us a moment later which calls can be merged, so try for about 12 seconds. */
    @Suppress("DEPRECATION")
    private fun merge(s: CallService) {
        val a = c1; val b = c2
        if (a == null || b == null) return
        tries++
        when {
            conf != null -> {}
            b.conferenceableCalls.contains(a) -> b.conference(a)
            a.conferenceableCalls.contains(b) -> a.conference(b)
            a.details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) -> a.mergeConference()
            b.details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) -> b.mergeConference()
        }
        check(s)
        if (step != Step.MERGING) return
        if (tries < 6) later(2000, Step.MERGING) { merge(s) }
        else {
            val offered = b.conferenceableCalls.isNotEmpty() || a.conferenceableCalls.isNotEmpty()
            say(Step.FAILED, if (offered) "The operator refused to merge the calls" else "This SIM does not offer merging. Ask the operator for conference calls")
        }
    }

    private fun fail(s: CallService, m: String) {
        say(Step.FAILED, m)
        c1?.let { if (it in CallService.calls) it.unhold() }
    }

    fun removed(s: CallService, c: Call) {
        if (!running) return
        val why = c.details.disconnectCause?.let { when (it.code) { DisconnectCause.BUSY -> "was busy"; DisconnectCause.REJECTED -> "declined"; DisconnectCause.MISSED -> "did not answer"; else -> "ended the call" } } ?: "ended the call"
        when {
            step == Step.JOINED && (c == conf || c == c1 || c == c2) -> { say(Step.DONE, "Call finished"); hangUpOurs() }
            c == c1 -> { say(Step.FAILED, "Person 1 $why"); hangUpOurs() }
            c == c2 -> fail(s, "Person 2 $why. Person 1 is still on the line")
        }
    }

    fun hangUpOurs() = listOfNotNull(conf, c1, c2).forEach { if (it in CallService.calls) it.disconnect() }

    fun stop() {
        if (running) say(Step.DONE, "Stopped")
        hangUpOurs()
    }
}

class CallService : InCallService() {
    private val cb = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) = update()
        override fun onDetailsChanged(call: Call, details: Call.Details) = update()
        override fun onChildrenChanged(call: Call, children: MutableList<Call>) = update()
        override fun onConferenceableCallsChanged(call: Call, l: MutableList<Call>) = update()
    }

    override fun onCreate() { super.onCreate(); live = this }
    override fun onDestroy() { live = null; calls.clear(); notes().cancel(1); super.onDestroy() }

    override fun onCallAdded(call: Call) {
        calls.add(call)
        call.registerCallback(cb)
        Bridge.added(this, call)
        update()
        try { startActivity(Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { /* the notification opens it */ }
    }

    override fun onCallRemoved(call: Call) {
        calls.remove(call)
        call.unregisterCallback(cb)
        Bridge.removed(this, call)
        update()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onCallAudioStateChanged(a: CallAudioState?) { screen?.invoke() }

    private fun update() { Bridge.check(this); note(); screen?.invoke() }

    private fun notes(): NotificationManager {
        val n = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (n.getNotificationChannel("in") == null) {
            n.createNotificationChannel(NotificationChannel("in", "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) }) // Android plays the ringtone
            n.createNotificationChannel(NotificationChannel("on", "Ongoing calls", NotificationManager.IMPORTANCE_LOW))
        }
        return n
    }

    @Suppress("DEPRECATION")
    private fun note() {
        val nm = notes()
        if (calls.isEmpty()) { nm.cancel(1); return }
        val ring = calls.firstOrNull { it.state == Call.STATE_RINGING }
        val open = PendingIntent.getActivity(this, 1, Intent(this, CallActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun act(a: String, t: String) = Notification.Action.Builder(null, t, PendingIntent.getBroadcast(this, a.hashCode(), Intent(this, ActionReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()
        val b = Notification.Builder(this, if (ring != null) "in" else "on").setSmallIcon(R.drawable.ic_note).setOngoing(true).setContentIntent(open).setCategory(Notification.CATEGORY_CALL)
        if (ring != null) b.setContentTitle("Incoming call").setContentText(who(ring)).setFullScreenIntent(open, true).addAction(act("no", "Decline")).addAction(act("yes", "Answer"))
        else b.setContentTitle(if (Bridge.running) Bridge.message else "Call in progress").setContentText("Tap to open").addAction(act("end", "End call"))
        nm.notify(1, b.build())
    }

    companion object {
        val calls = ArrayList<Call>()
        var live: CallService? = null
        var screen: (() -> Unit)? = null
        fun who(c: Call): String = c.details.callerDisplayName?.takeIf { it.isNotBlank() } ?: Bridge.numberOf(c).ifEmpty { if (c.details.hasProperty(Call.Details.PROPERTY_CONFERENCE)) "Merged call" else "Hidden number" }

        @Suppress("DEPRECATION")
        fun answer() = calls.firstOrNull { it.state == Call.STATE_RINGING }?.answer(VideoProfile.STATE_AUDIO_ONLY)

        @Suppress("DEPRECATION")
        fun decline() = calls.firstOrNull { it.state == Call.STATE_RINGING }?.reject(false, null)
        fun endAll() { Bridge.stop(); calls.filter { it.parent == null }.forEach { it.disconnect() } }
    }
}

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) { "yes" -> CallService.answer(); "no" -> CallService.decline(); "end" -> CallService.endAll() }
    }
}
