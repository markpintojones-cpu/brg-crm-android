package ae.bathtubrepair.merge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Small building blocks shared by the two screens. */
abstract class Screen : Activity() {
    protected val purple = 0xFF5B3CC4.toInt()
    protected val ink = 0xFF17142B.toInt()
    protected val muted = 0xFF5E5A73.toInt()
    protected val green = 0xFF0F6B42.toInt()
    protected val red = 0xFFB42318.toInt()
    protected lateinit var box: LinearLayout
    protected fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(14), dp(20), dp(24)) }
        val s = ScrollView(this).apply { setBackgroundColor(0xFFF5F4FB.toInt()); isFillViewport = true; addView(box) }
        s.setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(0, i.systemWindowInsetTop, 0, i.systemWindowInsetBottom)
            i
        }
        setContentView(s)
    }

    protected fun round(fill: Int, line: Int) = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(fill); setStroke(dp(1), line) }
    protected fun add(v: View, top: Int = 12) = box.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
    protected fun text(s: String, size: Float, color: Int, bold: Boolean = false, top: Int = 12) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); setLineSpacing(0f, 1.2f); if (bold) typeface = Typeface.DEFAULT_BOLD
    }.also { add(it, top) }
    protected fun make(s: String, fill: Int, fg: Int, tap: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; minHeight = dp(54); stateListAnimator = null
        setTextColor(fg); background = round(fill, if (fill == 0xFFFFFFFF.toInt()) 0xFFE6E3F5.toInt() else fill); setOnClickListener { tap() }
    }
    protected fun button(s: String, tap: () -> Unit) = make(s, 0xFFFFFFFF.toInt(), ink, tap).also { add(it) }
    protected fun main(s: String, color: Int = purple, tap: () -> Unit) = make(s, color, 0xFFFFFFFF.toInt(), tap).also { add(it) }
    protected fun pair(vararg b: Button) = add(LinearLayout(this).apply {
        b.forEachIndexed { i, x -> addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(10) }) }
    })
    protected fun say(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}

class MainActivity : Screen() {
    private var a = ""
    private var b = ""
    private var sim = 0
    private var shown = false

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); take(intent) }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }
    private fun take(i: Intent) { if (i.action == Intent.ACTION_DIAL) i.data?.schemeSpecificPart?.let { a = it } }
    override fun onResume() { super.onResume(); Bridge.changed = { draw() }; Line.changed = { draw() }; Line.run(this); draw() }
    override fun onPause() { super.onPause(); Bridge.changed = null; Line.changed = null }
    override fun onActivityResult(q: Int, r: Int, d: Intent?) { @Suppress("DEPRECATION") super.onActivityResult(q, r, d); Line.run(this); draw() }

    private fun role() = getSystemService(RoleManager::class.java)
    private fun ready() = role().isRoleHeld(RoleManager.ROLE_DIALER)

    @SuppressLint("MissingPermission")
    private fun accounts(): List<PhoneAccountHandle> = try {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) (getSystemService(TELECOM_SERVICE) as TelecomManager).callCapablePhoneAccounts else emptyList()
    } catch (e: SecurityException) { emptyList() }

    private fun field(hint: String, value: String, set: (String) -> Unit) = EditText(this).apply {
        this.hint = hint; setText(value); inputType = InputType.TYPE_CLASS_PHONE; textSize = 19f; setTextColor(ink); setHintTextColor(muted); setPadding(dp(16), 0, dp(16), 0); minHeight = dp(56)
        background = round(0xFFFFFFFF.toInt(), 0xFFE6E3F5.toInt())
        addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { set(s.toString()) }
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
        })
    }.also { add(it, 6) }

    private var code = ""
    private var typing = false
    override fun onRequestPermissionsResult(q: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(q, p, r); draw() }

    /** The office phone part: connect with a code, go on or off duty. */
    private fun team() {
        text("Calls for the team", 19f, ink, true, 6)
        if (!Line.connected(this)) {
            text("In the CRM open Team chat, then Phone system, then Office phone, and get a code.", 15f, muted, false, 4)
            field("8-digit code", code) { code = it }
            main(if (typing) "Connecting…" else "Connect this phone") {
                val d = code.filter { it.isDigit() }
                if (d.length != 8) say("Type the 8 digits from the CRM.")
                else if (!typing) {
                    typing = true
                    kotlin.concurrent.thread {
                        val e = Line.pair(applicationContext, d)
                        runOnUiThread { typing = false; if (e == null) { code = ""; Line.run(this) } else say(e); if (!isDestroyed) draw() }
                    }
                }
            }
            return
        }
        val on = Line.on(this)
        text(if (on) Line.state else "Off. The team can't call through this phone.", 16f, if (on && Line.state == "Online") green else if (on) purple else muted, true, 4)
        val go = { v: Boolean -> Line.prefs(this).edit().putBoolean("on", v).apply(); Line.run(this); draw() }
        if (on) button("Stop taking calls for the team") { go(false) } else main("Take calls for the team") { go(true) }
        if (on) text("Keep this phone charging, on the internet, and with this app as the phone app. After a restart, open this app once.", 14f, muted)
        if (!(getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName))
            button("Battery setting: choose not optimised") { try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e: Exception) { say("Open Settings, Battery, and set BRG Merge to Unrestricted.") } }
        button("Disconnect from the CRM") { Line.forget(this); Line.run(this); draw() }
    }

    private fun draw() {
        if (currentFocus is EditText && !typing && Line.connected(this) == shown) return // don't disturb someone who is typing
        shown = Line.connected(this)
        box.removeAllViews()
        text("BRG Merge", 26f, ink, true)
        if (!ready()) {
            text("Android only lets the main phone app merge calls. Make this the phone app while you test. You can change it back at any time.", 16f, muted)
            main("Make it the phone app") {
                if (!role().isRoleAvailable(RoleManager.ROLE_DIALER)) say("This device can't change its phone app.")
                else @Suppress("DEPRECATION") startActivityForResult(role().createRequestRoleIntent(RoleManager.ROLE_DIALER), 1)
            }
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            button("Allow call notifications") { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2) }
        val acc = accounts()
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED)
            main("Allow access to calls") { requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE), 3) }
        sim = Line.prefs(this).getInt("sim", 0)
        if (acc.size > 1) {
            text("Call from", 14f, ink, true)
            pair(*acc.take(2).mapIndexed { i, _ -> make("SIM ${i + 1}", if (sim == i) purple else 0xFFFFFFFF.toInt(), if (sim == i) 0xFFFFFFFF.toInt() else ink) { Line.prefs(this).edit().putInt("sim", i).apply(); draw() } }.toTypedArray())
        }
        team()
        text("Try it by hand", 19f, ink, true, 26)
        text("Rings person 1, then person 2, and merges the calls by itself. Use two phones of your own for the first test.", 16f, muted)
        text("Person 1 (staff)", 14f, ink, true, 18)
        field("050 123 4567", a) { a = it }
        text("Person 2 (customer)", 14f, ink, true)
        field("050 123 4567", b) { b = it }
        val busy = CallService.lines.isNotEmpty()
        if (busy) main("Open the call") { startActivity(Intent(this, CallActivity::class.java)) }
        else {
            main("Call both and merge") {
                val x = a.filter { it.isDigit() || it == '+' }; val y = b.filter { it.isDigit() || it == '+' }
                when {
                    x.length < 7 || y.length < 7 -> say("Type both phone numbers.")
                    x.takeLast(8) == y.takeLast(8) -> say("Use two different numbers.")
                    else -> Bridge.start(this, x, y, acc.getOrNull(sim))
                }
            }
            button("Call only person 1") {
                val x = a.filter { it.isDigit() || it in "+*#" }
                if (x.isEmpty()) say("Type a number first.") else try {
                    @SuppressLint("MissingPermission")
                    val e = Bundle().apply { acc.getOrNull(sim)?.let { putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) } }
                    (getSystemService(TELECOM_SERVICE) as TelecomManager).placeCall(Uri.fromParts("tel", x, null), e)
                } catch (e: SecurityException) { say("Allow phone calls for this app first.") }
            }
        }
        if (Bridge.log.isNotEmpty()) {
            text("Last test", 14f, ink, true, 22)
            text(Bridge.log.joinToString("\n"), 15f, if (Bridge.step == Bridge.Step.FAILED) red else muted, false, 6)
        }
        button("Change the phone app back") { try { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } catch (e: Exception) { say("Open Settings, Apps, Default apps, Phone app.") } }
    }
}

/** The screen during any call: answer, hang up, mute, speaker, merge by hand and tones. */
class CallActivity : Screen() {
    private var keys = false
    override fun onResume() { super.onResume(); CallService.screen = { draw() }; Bridge.changed = { draw() }; draw() }
    override fun onPause() { super.onPause(); CallService.screen = null; Bridge.changed = null }

    @Suppress("DEPRECATION")
    private fun stateOf(c: Call) = when (c.state) {
        Call.STATE_RINGING -> "Incoming"; Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_PULLING_CALL -> "Ringing"; Call.STATE_ACTIVE -> "Connected"
        Call.STATE_HOLDING -> "On hold"; Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED -> "Ended"; Call.STATE_SELECT_PHONE_ACCOUNT -> "Choose a SIM"; else -> "Starting"
    }

    @Suppress("DEPRECATION")
    private fun draw() {
        val s = CallService.live
        val l = CallService.lines.toList()
        if (s == null || l.isEmpty()) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }
        box.removeAllViews()
        if (Bridge.step != Bridge.Step.IDLE && Bridge.message.isNotEmpty() && (Bridge.running || Bridge.step == Bridge.Step.FAILED))
            text(listOf(Bridge.label, Bridge.message).filter { it.isNotEmpty() }.joinToString("\n"), 22f, when (Bridge.step) { Bridge.Step.JOINED -> green; Bridge.Step.FAILED -> red; else -> purple }, true, 20)
        l.forEach { c ->
            text(CallService.who(c), 20f, ink, true, 18)
            text(stateOf(c) + if (c.parent != null) ", in the merged call" else "", 15f, muted, false, 2)
            if (c.state == Call.STATE_SELECT_PHONE_ACCOUNT) {
                val acc = try { (getSystemService(TELECOM_SERVICE) as TelecomManager).callCapablePhoneAccounts } catch (e: SecurityException) { emptyList() }
                pair(*acc.take(2).mapIndexed { i, h -> make("SIM ${i + 1}", purple, 0xFFFFFFFF.toInt()) { c.phoneAccountSelected(h, false) } }.toTypedArray())
            }
        }
        if (l.any { it.state == Call.STATE_RINGING }) { pair(make("Decline", red, 0xFFFFFFFF.toInt()) { CallService.decline() }, make("Answer", 0xFF0F7A4B.toInt(), 0xFFFFFFFF.toInt()) { CallService.answer() }); if (l.size == 1) return }
        val au = s.callAudioState
        val mute = au?.isMuted == true
        val loud = au?.route == CallAudioState.ROUTE_SPEAKER
        pair(make(if (mute) "Microphone off" else "Mute", if (mute) purple else 0xFFFFFFFF.toInt(), if (mute) 0xFFFFFFFF.toInt() else ink) { s.setMuted(!mute) },
            make(if (loud) "Speaker on" else "Speaker", if (loud) purple else 0xFFFFFFFF.toInt(), if (loud) 0xFFFFFFFF.toInt() else ink) { s.setAudioRoute(if (loud) CallAudioState.ROUTE_WIRED_OR_EARPIECE else CallAudioState.ROUTE_SPEAKER) })
        val act = l.firstOrNull { it.state == Call.STATE_ACTIVE && it.parent == null }
        val held = l.firstOrNull { it.state == Call.STATE_HOLDING && it.parent == null }
        if (act != null && held != null && !Bridge.running) pair(make("Swap", 0xFFFFFFFF.toInt(), ink) { held.unhold() }, make("Merge", 0xFFFFFFFF.toInt(), ink) { if (act.conferenceableCalls.contains(held)) act.conference(held) else act.mergeConference() })
        else if (held != null && act == null) button("Take off hold") { held.unhold() }
        button(if (keys) "Hide keypad" else "Keypad") { keys = !keys; draw() }
        if (keys && act != null) listOf("123", "456", "789", "*0#").forEach { r -> pair(*r.map { k -> make(k.toString(), 0xFFFFFFFF.toInt(), ink) { act.playDtmfTone(k); box.postDelayed({ act.stopDtmfTone() }, 180) } }.toTypedArray()) }
        main(if (l.size > 1) "End all calls" else "End call", red) { CallService.endAll() }
    }
}
