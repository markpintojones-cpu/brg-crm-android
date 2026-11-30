package ae.bathtubrepair.crm

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Test builds update themselves: on start the app looks at the newest test build on GitHub and, if it is newer,
 * offers to install it. Android always asks the person to confirm an install that doesn't come from the Play Store.
 * Play Store builds don't do this: the Play Store updates them.
 */
object Updater {
    private const val RELEASES = "https://api.github.com/repos/markpintojones-cpu/brg-crm-android/releases?per_page=5"
    private const val CHECK_EVERY = 3 * 60 * 60 * 1000L

    fun check(a: Activity, loud: Boolean = false) {
        if (!BuildConfig.DEBUG) return
        val p = a.getSharedPreferences("brg", Activity.MODE_PRIVATE)
        if (!loud && System.currentTimeMillis() - p.getLong("upd_at", 0) < CHECK_EVERY) return
        p.edit().putLong("upd_at", System.currentTimeMillis()).apply()
        thread(name = "update-check") {
            try {
                val c = URL(RELEASES).openConnection() as HttpURLConnection
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "BRGCRMApp")
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
                if (c.responseCode != 200) return@thread
                val list = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
                var best = 0
                var apk = ""
                for (i in 0 until list.length()) {
                    val r = list.getJSONObject(i)
                    val n = r.optString("tag_name").removePrefix("build-").toIntOrNull() ?: continue
                    val assets = r.optJSONArray("assets") ?: continue
                    for (j in 0 until assets.length()) {
                        val asset = assets.getJSONObject(j)
                        if (asset.optString("name").endsWith(".apk") && n > best) {
                            best = n
                            apk = asset.optString("browser_download_url")
                        }
                    }
                }
                val skipped = p.getInt("upd_skip", 0)
                if (best > BuildConfig.VERSION_CODE && apk.startsWith("https://github.com/") && (loud || best != skipped)) {
                    a.runOnUiThread { offer(a, best, apk) }
                } else if (loud) {
                    a.runOnUiThread { Toast.makeText(a, "You have the newest version.", Toast.LENGTH_LONG).show() }
                }
            } catch (e: Exception) {
                // No internet: try again next start.
            }
        }
    }

    private fun offer(a: Activity, build: Int, url: String) {
        if (a.isFinishing) return
        AlertDialog.Builder(a)
            .setTitle("Update available")
            .setMessage("A newer version of BRG CRM (test build $build) is ready. It takes a few seconds and keeps your login.")
            .setPositiveButton("Update now") { _, _ -> download(a, url) }
            .setNegativeButton("Later") { _, _ -> a.getSharedPreferences("brg", Activity.MODE_PRIVATE).edit().putInt("upd_skip", build).apply() }
            .show()
    }

    private fun download(a: Activity, url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "Allow BRG CRM to install updates, then go back and tap Update now again.", Toast.LENGTH_LONG).show()
            a.getSharedPreferences("brg", Activity.MODE_PRIVATE).edit().putLong("upd_at", 0).apply()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
            return
        }
        Toast.makeText(a, "Downloading the update…", Toast.LENGTH_SHORT).show()
        thread(name = "update-download") {
            try {
                val dir = File(a.cacheDir, "update").apply { mkdirs() }
                val f = File(dir, "BRG-CRM-update.apk")
                var link = url
                var c: HttpURLConnection
                var hops = 0
                while (true) { // GitHub sends the file from another address
                    c = URL(link).openConnection() as HttpURLConnection
                    c.instanceFollowRedirects = false
                    c.setRequestProperty("User-Agent", "BRGCRMApp")
                    c.connectTimeout = 15_000
                    c.readTimeout = 60_000
                    val code = c.responseCode
                    if (code in 300..399 && hops++ < 5) { link = c.getHeaderField("Location") ?: break; c.disconnect(); continue }
                    break
                }
                if (!link.startsWith("https://")) throw Exception("insecure")
                c.inputStream.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                val uri = FileProvider.getUriForFile(a, a.packageName + ".files", f)
                a.runOnUiThread {
                    a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } catch (e: Exception) {
                a.runOnUiThread { Toast.makeText(a, "The update could not be downloaded. Try again later.", Toast.LENGTH_LONG).show() }
            }
        }
    }
}
