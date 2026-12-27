package ae.bathtubrepair.calls

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/** One screen: connect the phone, give the two permissions, see that it works, open the call list. */
class MainActivity : Activity() {

    private val purple = 0xFF5B3CC4.toInt()
    private val ink = 0xFF17142B.toInt()
    private val muted = 0xFF5E5A73.toInt()
    private lateinit var box: LinearLayout
    private var asked = false

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24)) }
        val scroll = ScrollView(this).apply { setBackgroundColor(0xFFF5F4FB.toInt()); isFillViewport = true; addView(box) }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        draw()
        if (CallSync.connected(this) && CallSync.allowed(this)) {
            CallSync.regular(this)
            check(false)
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        draw()
    }

    private fun check(loud: Boolean) {
        thread {
            val ok = try { CallSync.sync(applicationContext) } catch (e: Exception) { false }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (loud || !CallSync.connected(this)) draw()
                if (loud) say(if (ok) "Checked. The CRM is up to date." else "Could not reach the CRM. It will try again by itself.")
            }
        }
    }

    private fun draw() {
        box.removeAllViews()
        text("BRG Calls", 26f, ink, true)
        if (!CallSync.connected(this)) {
            text("Connect this phone to your CRM. In the CRM open Follow-up calls, then Phone, then Get a code.", 16f, muted)
            val code = EditText(this).apply {
                hint = "8-digit code"
                inputType = InputType.TYPE_CLASS_NUMBER
                textSize = 22f
                setTextColor(ink)
                setHintTextColor(muted)
                gravity = Gravity.CENTER
                background = round(0xFFFFFFFF.toInt(), 0xFFE6E3F5.toInt())
                minHeight = dp(56)
            }
            add(code, 20)
            button("Connect", true) { b ->
                val digits = code.text.filter { it.isDigit() }.toString()
                if (digits.length != 8) { say("Type the 8 digits from the CRM."); return@button }
                b.isEnabled = false
                b.text = "Connecting…"
                thread {
                    val err = CallSync.pair(applicationContext, digits)
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        if (err != null) { say(err); b.isEnabled = true; b.text = "Connect" } else draw()
                    }
                }
            }
            text("This app sends missed calls to the CRM: the number and the time. It also tells the CRM when you have spoken to one of those same numbers. Your other calls, names and recordings are never sent.", 14f, muted)
            return
        }
        if (!CallSync.allowed(this)) {
            text("One more step: allow the app to see missed calls.", 16f, ink)
            button("Allow", true) {
                val blocked = asked && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG)
                asked = true
                if (blocked) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                else requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE), 1)
            }
            text("If Android does not ask, tap Allow again. On the page that opens choose Permissions and allow Phone and Call logs. If they are greyed out, open the menu at the top right and choose Allow restricted settings first.", 14f, muted)
        } else {
            val p = CallSync.prefs(this)
            val at = p.getLong("sent_at", 0)
            text("Connected and watching for missed calls", 18f, 0xFF0F6B42.toInt(), true)
            text(
                if (at == 0L) "No missed calls sent yet. To test, ring this phone from another number and don't answer."
                else "Missed calls sent: ${p.getInt("sent", 0)}. Last one ${DateUtils.getRelativeTimeSpanString(at)}.", 16f, muted
            )
            button("Open the call list", true) { open("${CallSync.HOST}/crm/#followcalls") }
            button("Check now", false) { check(true) }
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                button("Keep it running (battery setting)", false) {
                    try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e: Exception) { say("Open Settings, Battery, and set BRG Calls to Unrestricted.") }
                }
                text("Some phones close apps to save battery. Find BRG Calls in that list and set it to not optimised.", 14f, muted)
            }
        }
        button("Disconnect this phone", false) {
            AlertDialog.Builder(this).setMessage("Stop sending missed calls from this phone?")
                .setPositiveButton("Disconnect") { _, _ -> CallSync.disconnect(this); draw() }
                .setNegativeButton("Cancel", null).show()
        }
        text("Version ${BuildConfig.VERSION_NAME}", 13f, muted)
    }

    private fun open(url: String) = try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { say("No browser found on this phone.") }

    private fun say(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun round(fill: Int, line: Int) = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(fill); setStroke(dp(1), line) }

    private fun add(v: View, top: Int) = box.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = add(TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, 1.2f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }, 14)

    private fun button(s: String, main: Boolean, tap: (Button) -> Unit) = add(Button(this).apply {
        text = s
        isAllCaps = false
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        minHeight = dp(52)
        stateListAnimator = null
        setTextColor(if (main) 0xFFFFFFFF.toInt() else ink)
        background = if (main) round(purple, purple) else round(0xFFFFFFFF.toInt(), 0xFFE6E3F5.toInt())
        setOnClickListener { tap(this) }
    }, 14)
}
