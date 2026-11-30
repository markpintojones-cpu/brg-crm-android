package ae.bathtubrepair.crm

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * On-duty location: while a technician or driver is checked in, sends the phone's location to the CRM every few
 * minutes (the manager's Live map), also when the phone is locked or another app is open. It runs as a foreground
 * service, so Android always shows the "sharing your location" notification. It stops at check-out, when the CRM
 * says the person is no longer checked in, or when they tap Stop.
 */
class DutyService : Service(), LocationListener {

    private var url = ""
    private var nonce = ""
    private var minutes = 2
    private var lastSent = 0L
    private var listening = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (intent?.action == ACTION_STOP) {
            // Stopped by the person from the notification: don't start again by itself (turn on: long-press the icon).
            p.edit().putBoolean("duty_on", false).putString("duty_consent", "no").apply()
            stopEverything()
            return START_NOT_STICKY
        }
        if (intent != null && intent.hasExtra("url")) {
            p.edit()
                .putString("duty_url", intent.getStringExtra("url"))
                .putString("duty_nonce", intent.getStringExtra("nonce"))
                .putInt("duty_minutes", intent.getIntExtra("minutes", 2))
                .putBoolean("duty_on", true)
                .apply()
        }
        url = p.getString("duty_url", "") ?: ""
        nonce = p.getString("duty_nonce", "") ?: ""
        minutes = p.getInt("duty_minutes", 2).coerceIn(1, 30)
        if (!p.getBoolean("duty_on", false) || url.isEmpty() || !hasLocation(this)) {
            stopEverything()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, NOTE_ID, notification(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            )
        } catch (e: Exception) {
            // Android refused (for example the app was not on screen when asked): the web page keeps tracking while open.
            stopSelf()
            return START_NOT_STICKY
        }
        listen()
        return START_STICKY
    }

    private fun listen() {
        if (listening) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val every = minutes * 60_000L
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, every, 25f, this, Looper.getMainLooper())
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, every, 25f, this, Looper.getMainLooper())
            listening = true
            (lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER))?.let { onLocationChanged(it) }
        } catch (e: SecurityException) {
            stopEverything()
        }
    }

    override fun onLocationChanged(loc: Location) {
        val now = System.currentTimeMillis()
        if (now - lastSent < minutes * 60_000L - 15_000L) return
        lastSent = now
        val body = JSONObject()
            .put("lat", loc.latitude)
            .put("lng", loc.longitude)
            .put("acc", loc.accuracy.toInt())
            .put("speed", if (loc.hasSpeed()) loc.speed.toDouble() else JSONObject.NULL)
            .put("kind", "ping")
            .toString()
        val target = url
        val n = nonce
        thread(name = "duty-ping") {
            try {
                val c = URL(target).openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("X-WP-Nonce", n)
                c.setRequestProperty("User-Agent", "BRGCRMApp/${BuildConfig.VERSION_NAME} (duty)")
                CookieManager.getInstance().getCookie(target)?.let { c.setRequestProperty("Cookie", it) }
                c.outputStream.use { it.write(body.toByteArray()) }
                val code = c.responseCode
                val reply = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                c.disconnect()
                // Checked out on another device, or signed out: stop sharing.
                if (reply.contains("not checked in") || code == 401) {
                    getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("duty_on", false).apply()
                    android.os.Handler(Looper.getMainLooper()).post { stopEverything() }
                }
            } catch (e: Exception) {
                // No signal: the next location tries again.
            }
        }
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}

    private fun stopEverything() {
        try { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(this) } catch (e: Exception) { }
        listening = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        try { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(this) } catch (e: Exception) { }
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "On duty location", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while the app shares your location because you are checked in"
                setShowBadge(false)
            })
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, DutyService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_duty)
            .setContentTitle("On duty: sharing your location")
            .setContentText("The office sees you on the live map until you check out.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, "Stop sharing", stop)
            .build()
    }

    companion object {
        const val PREFS = "brg"
        const val CHANNEL = "duty"
        const val NOTE_ID = 7
        const val ACTION_STOP = "ae.bathtubrepair.crm.DUTY_STOP"

        fun hasLocation(ctx: Context) =
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun start(ctx: Context, url: String, nonce: String, minutes: Int) {
            val i = Intent(ctx, DutyService::class.java).putExtra("url", url).putExtra("nonce", nonce).putExtra("minutes", minutes)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("duty_on", false).apply()
            ctx.stopService(Intent(ctx, DutyService::class.java))
        }
    }
}
