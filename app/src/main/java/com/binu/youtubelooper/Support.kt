package com.binu.youtubelooper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.view.MotionEvent
import android.view.View
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.util.concurrent.TimeUnit

val http: OkHttpClient = OkHttpClient.Builder()
    .readTimeout(30, TimeUnit.SECONDS)
    .connectTimeout(20, TimeUnit.SECONDS)
    .build()

/** Lets NewPipe's YouTube search code make web requests. */
class OkDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val body = request.dataToSend()?.toRequestBody()
        val builder = okhttp3.Request.Builder()
            .method(request.httpMethod(), body)
            .url(request.url())
            .addHeader("User-Agent", USER_AGENT)
        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }
        http.newCall(builder.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("reCaptcha Challenge requested", request.url())
            return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
        }
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    }
}

/** A YouTube chapter (the labelled sections some videos have). */
data class Chapter(val title: String, val start: Float)

data class Favorite(val id: String, val title: String)

data class SavedLoop(val id: String, val title: String, val a: Float, val b: Float, val name: String = "")

/** Saved loops, kept on the phone. */
class LoopStore(context: Context) {
    private val prefs = context.getSharedPreferences("loops", Context.MODE_PRIVATE)

    fun all(): MutableList<SavedLoop> = try {
        val arr = JSONArray(prefs.getString("saved", "[]"))
        MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            SavedLoop(o.getString("id"), o.optString("title"), o.getDouble("a").toFloat(), o.getDouble("b").toFloat(), o.optString("name"))
        }
    } catch (e: Exception) {
        mutableListOf()
    }

    fun favorites(): MutableList<Favorite> = try {
        val arr = JSONArray(prefs.getString("favorites", "[]"))
        MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Favorite(o.getString("id"), o.optString("title"))
        }
    } catch (e: Exception) {
        mutableListOf()
    }

    fun saveFavorites(list: List<Favorite>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title)) }
        prefs.edit().putString("favorites", arr.toString()).apply()
    }

    fun recent(): MutableList<Favorite> = try {
        val arr = JSONArray(prefs.getString("recent", "[]"))
        MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Favorite(o.getString("id"), o.optString("title"))
        }
    } catch (e: Exception) {
        mutableListOf()
    }

    fun saveRecent(list: List<Favorite>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title)) }
        prefs.edit().putString("recent", arr.toString()).apply()
    }

    fun history(): MutableList<String> = try {
        val arr = JSONArray(prefs.getString("history", "[]"))
        MutableList(arr.length()) { arr.getString(it) }
    } catch (e: Exception) {
        mutableListOf()
    }

    fun saveHistory(list: List<String>) {
        prefs.edit().putString("history", JSONArray(list).toString()).apply()
    }

    fun save(list: List<SavedLoop>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title).put("a", it.a.toDouble()).put("b", it.b.toDouble()).put("name", it.name)) }
        prefs.edit().putString("saved", arr.toString()).apply()
    }
}

/** Progress bar showing the playhead and the A to B zone. Tap or drag to seek. */
class LoopBar(context: Context) : View(context) {
    var duration = 0f
    var position = 0f
    var a: Float? = null
    var b: Float? = null
    var onSeek: ((Float) -> Unit)? = null
    var chapters: List<Chapter> = emptyList()
    var onChapterHold: ((Int) -> Unit)? = null
    private var held = false
    private var dragChapter = -1
    private val gestures = android.view.GestureDetector(context, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onLongPress(e: MotionEvent) {
            if (chapters.size < 2 || duration <= 0f) return
            held = true
            val t = (e.x / width).coerceIn(0f, 1f) * duration
            val i = chapters.indexOfLast { it.start <= t }.coerceAtLeast(0)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onChapterHold?.invoke(i)
        }
    })
    private val gap = Paint().apply { color = Colors.BG }
    private val chapterText = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Colors.INK
        textSize = 13 * resources.displayMetrics.scaledDensity
        isFakeBoldText = true
    }

    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.PANEL }
    private val played = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FF0033 }
    private val zone = Paint().apply { color = 0x40FFFFFF }
    private val edge = Paint().apply { color = Colors.INK }
    private val head = Paint().apply { color = Colors.ACC }
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        r.set(0f, 0f, w, h)
        c.drawRoundRect(r, 16 * d, 16 * d, bg)
        if (duration <= 0f) return
        val x = { t: Float -> (t / duration).coerceIn(0f, 1f) * w }
        c.save()
        val clip = android.graphics.Path().apply { addRoundRect(r, 16 * d, 16 * d, android.graphics.Path.Direction.CW) }
        c.clipPath(clip)
        c.drawRect(0f, 0f, x(position), h, played)
        val aa = a
        val bb = b
        if (aa != null) c.drawRect(x(aa) - 2 * d, 0f, x(aa) + 2 * d, h, edge)
        if (aa != null && bb != null && bb > aa) {
            c.drawRect(x(aa), 0f, x(bb), h, zone)
            c.drawRect(x(bb) - 2 * d, 0f, x(bb) + 2 * d, h, edge)
        }
        // chapter dividers and names
        if (chapters.size > 1) {
            chapters.forEachIndexed { i, ch ->
                val sx = x(ch.start)
                if (i > 0) c.drawRect(sx - 1.5f * d, 0f, sx + 1.5f * d, h, gap)
                val ex = if (i + 1 < chapters.size) x(chapters[i + 1].start) else w
                val room = ex - sx - 12 * d
                if (h >= 40 * d && room > 24 * d) {
                    val name = android.text.TextUtils.ellipsize(ch.title, chapterText, room, android.text.TextUtils.TruncateAt.END)
                    c.drawText(name, 0, name.length, sx + 7 * d, 6 * d - chapterText.ascent(), chapterText)
                }
            }
        }
        c.drawRect(x(position) - 3 * d, 0f, x(position) + 3 * d, h, head)
        c.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (duration <= 0f) return false
        gestures.onTouchEvent(e)
        val t = (e.x / width).coerceIn(0f, 1f) * duration
        if (e.action == MotionEvent.ACTION_DOWN) held = false
        if (held) return true
        when (e.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                // little tick each time the finger crosses into another chapter
                if (chapters.size > 1) {
                    val ci = chapters.indexOfLast { it.start <= t }
                    if (e.action == MotionEvent.ACTION_MOVE && ci != dragChapter) {
                        performHapticFeedback(
                            if (android.os.Build.VERSION.SDK_INT >= 34) android.view.HapticFeedbackConstants.SEGMENT_TICK
                            else android.view.HapticFeedbackConstants.CLOCK_TICK
                        )
                    }
                    dragChapter = ci
                }
                position = t
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                onSeek?.invoke(t)
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

object Colors {
    // YouTube-style dark mode: near-black, dark greys, YouTube red
    const val BG = 0xFF0F0F0F.toInt()
    const val PANEL = 0xFF212121.toInt()
    const val KEY = 0xFF2E2E2E.toInt()
    const val INK = 0xFFF1F1F1.toInt()
    const val DIM = 0xFFAAAAAA.toInt()
    const val ACC = 0xFFFF0033.toInt()       // YouTube red: loop on, now playing
    const val ACC_INK = 0xFFFFFFFF.toInt()
    const val MARK = 0xFFFF4E45.toInt()      // lighter red: A and B markers once set
    const val MARK_DARK = 0xFF4A1418.toInt() // dark red: A and B not set yet
    const val MARK_INK = 0xFFFFFFFF.toInt()
    const val DANGER = 0xFF3A1A1D.toInt()
}

/**
 * Keeps the app alive (with a small notification) while music plays,
 * so the loop keeps going if the screen turns off.
 */
class PlaybackService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("play", "Playback", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, "play")
            .setContentTitle("YouTube Looper")
            .setContentText(intent?.getStringExtra("title")?.ifBlank { null } ?: "Playing")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, n)
        }
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "youtubelooper:play")
                .apply { acquire(4 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        super.onDestroy()
    }
}
