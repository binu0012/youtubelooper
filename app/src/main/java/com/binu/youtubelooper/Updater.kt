package com.binu.youtubelooper

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import org.json.JSONObject

/**
 * Checks this repo's GitHub release for a newer build and installs it.
 * Android asks to confirm the first time; after the app has updated itself once,
 * Android 12+ can let later updates go through without a prompt.
 */
object Updater {
    private const val API = "https://api.github.com/repos/binu0012/youtubelooper/releases/latest"
    private const val APK = "https://github.com/binu0012/youtubelooper/releases/latest/download/YouTubeLooper.apk"

    fun currentBuild(ctx: Context): Long {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    /** Network: call off the main thread. Returns the newer build number, or null. */
    fun newerBuild(ctx: Context): Long? = try {
        val req = okhttp3.Request.Builder().url(API).header("Accept", "application/vnd.github+json").build()
        val body = http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null } ?: return null
        val name = JSONObject(body).optString("name")
        val remote = Regex("build (\\d+)").find(name)?.groupValues?.get(1)?.toLongOrNull()
        if (remote != null && remote > currentBuild(ctx)) remote else null
    } catch (e: Exception) {
        null
    }

    /** Network: call off the main thread. Downloads the APK straight into Android's installer. */
    fun install(ctx: Context) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { session ->
            val resp = http.newCall(okhttp3.Request.Builder().url(APK).build()).execute()
            resp.use { r ->
                if (!r.isSuccessful) throw IllegalStateException("Download failed (${r.code})")
                val src = r.body?.byteStream() ?: throw IllegalStateException("Empty download")
                session.openWrite("app.apk", 0, -1).use { out -> src.copyTo(out); session.fsync(out) }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val done = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags)
            session.commit(done.intentSender)
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Toast.makeText(
                ctx, "Update didn't install: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"),
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
