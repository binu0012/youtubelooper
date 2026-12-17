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

data class Playlist(var name: String, val ids: MutableList<String>)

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

    fun playlists(): MutableList<Playlist> = try {
        val arr = JSONArray(prefs.getString("playlists", "[]"))
        MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val ids = o.optJSONArray("ids") ?: JSONArray()
            Playlist(o.getString("name"), MutableList(ids.length()) { ids.getString(it) })
        }
    } catch (e: Exception) {
        mutableListOf()
    }

    fun savePlaylists(list: List<Playlist>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("name", it.name).put("ids", JSONArray(it.ids))) }
        prefs.edit().putString("playlists", arr.toString()).apply()
    }

    /** id -> [play count, last played millis] */
    fun stats(): MutableMap<String, LongArray> = try {
        val o = JSONObject(prefs.getString("stats", "{}"))
        val m = mutableMapOf<String, LongArray>()
        o.keys().forEach { k -> val a = o.getJSONArray(k); m[k] = longArrayOf(a.getLong(0), a.getLong(1)) }
        m
    } catch (e: Exception) {
        mutableMapOf()
    }

    fun saveStats(m: Map<String, LongArray>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, JSONArray().put(v[0]).put(v[1])) }
        prefs.edit().putString("stats", o.toString()).apply()
    }

    fun getString(k: String, d: String) = prefs.getString(k, d) ?: d
    fun putString(k: String, v: String) = prefs.edit().putString(k, v).apply()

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
    /** While dragging: time under the finger and its x on the bar; null when the finger lifts. */
    var onScrub: ((Float?, Float) -> Unit)? = null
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
        typeface = Fonts.bold
    }

    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.PANEL }
    private val played = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FF0033 }
    /** Loop on: A/B markers in gold. Set but not looping: white. */
    var looping = false
    private val zone = Paint()
    private val edge = Paint()
    private val head = Paint().apply { color = Colors.RED }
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
        edge.color = if (looping) Colors.MARK else Colors.INK
        zone.color = if (looping) 0x45D9BC6A else 0x33FFFFFF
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
        if (held || e.action == MotionEvent.ACTION_CANCEL) { onScrub?.invoke(null, 0f); return true }
        when (e.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                onScrub?.invoke(t, e.x.coerceIn(0f, width.toFloat()))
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
                onScrub?.invoke(null, 0f)
                onSeek?.invoke(t)
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

/**
 * Glowing light that travels around the edge of the cover while a loop plays.
 * Drawn as a few soft strokes (no blur needed), with a rotating gold sweep.
 */
class LoopGlowView(context: Context) : View(context) {
    /** Comment view: don't draw (the cover is tucked away). Fades back in when turned off. */
    var paused = false
        set(v) {
            if (field == v) return
            field = v
            animate().cancel()
            if (v) alpha = 0f else { alpha = 0f; animate().alpha(1f).setDuration(350).start() }
            invalidate()
        }

    /** Landscape turns the bird off: just the glowing border. */
    var birdEnabled = true
    private var offAt = 0L
    var active = false
        set(v) {
            if (!v && field) offAt = android.os.SystemClock.uptimeMillis()
            if (v && !field && !freshSong && android.os.SystemClock.uptimeMillis() - offAt < 1500) {
                // only a blip (e.g. YouTube's player buffering after the jump back to A): keep going, no new bird
                field = v; invalidate(); return
            }
            if (v && !field) {
                freshSong = false
                val now = android.os.SystemClock.uptimeMillis()
                introStart = now
                lastFrame = now
                if (birdEnabled) level = 1f   // without the bird, the border just fades in
                sparkles.clear()
                burst = false
            }
            if (!v && field) stopBuzz()
            if (field != v) { field = v; invalidate() }
        }
    /** A new song is loading: its loop starting must count as a real start (bird plays), not a blip. */
    fun newSong() { offAt = 0L; freshSong = true }
    private var freshSong = false

    /** Play the bird again (e.g. when switching to another loop while one is already playing). */
    fun replay() {
        if (!active || !birdEnabled) return
        val now = android.os.SystemClock.uptimeMillis()
        introStart = now
        lastFrame = now
        level = 1f
        burst = false
        invalidate()
    }
    private val vib: android.os.Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= 31)
            context.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(android.os.Vibrator::class.java)
    }

    /**
     * A vibration that follows the bird: light wing-flutter taps on the lap,
     * a rising rumble as it dives at you, then a punchy burst.
     */
    private fun buzz() {
        val v = vib ?: return
        if (!v.hasVibrator()) return
        try {
            val timings = mutableListOf<Long>()
            val amps = mutableListOf<Int>()
            repeat(7) { timings += 14L; amps += 70; timings += 86L; amps += 0 }    // lap: flutter taps (~0.7 s)
            for (a in intArrayOf(30, 55, 85, 120, 160)) { timings += 70L; amps += a } // dive: rising rumble
            timings += 40L; amps += 0
            timings += 70L; amps += 255                                             // burst
            timings += 50L; amps += 110
            timings += 40L; amps += 40
            val effect = if (v.hasAmplitudeControl())
                android.os.VibrationEffect.createWaveform(timings.toLongArray(), amps.toIntArray(), -1)
            else android.os.VibrationEffect.createWaveform(
                // phones without strength control: off/on pairs (taps, a long rumble, a burst)
                longArrayOf(0, 14, 86, 14, 86, 14, 86, 14, 86, 14, 86, 14, 86, 14, 86, 350, 40, 160),
                -1
            )
            v.vibrate(effect)
        } catch (e: Exception) { }
    }

    private fun stopBuzz() { try { vib?.cancel() } catch (e: Exception) { } }

    private val d = resources.displayMetrics.density
    private val radius = 20 * d
    private var angle = 0f
    private var level = 0f
    private var introStart = 0L
    private var lastFrame = 0L
    private val lapSecs = 0.7f      // one quick lap around the cover, steady speed
    private val exitSecs = 0.75f    // then straight on out toward you, no pause
    private val startFrac = 0.1f
    private val rect = RectF()
    private val m = android.graphics.Matrix()
    private val strokes = listOf(22f to 0.10f, 15f to 0.18f, 9f to 0.32f, 4f to 1f).map { (w, a) ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = w * d } to a
    }
    private var shader: android.graphics.SweepGradient? = null

    // flight path (just inside the edge) and the border the bird lights up
    private val path = android.graphics.Path()
    private var pm: android.graphics.PathMeasure? = null
    private var perim = 0f
    private val glowPath = android.graphics.Path()
    private var glowPm: android.graphics.PathMeasure? = null
    private var glowLen = 0f
    private val seg = android.graphics.Path()
    private val pos = FloatArray(2)
    private val tan = FloatArray(2)
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = android.graphics.Path()
    private var burst = false

    // golden songbird palette
    private val LIGHT = 0xFFFFF3B0.toInt()
    private val YELLOW = 0xFFFFD84D.toInt()
    private val GOLD = 0xFFD4AF37.toInt()
    private val DEEP = 0xFFB8860B.toInt()
    private val BEAK = 0xFFF2A93B.toInt()
    private val EYE = 0xFF3A2A05.toInt()

    private class Sparkle(var x: Float, var y: Float, val vx: Float, val vy: Float, var life: Float, val max: Float, val size: Float)
    private val sparkles = ArrayList<Sparkle>()
    private val rnd = java.util.Random()

    private fun a(c: Int, alpha: Float) = (c and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)

    /** The cover this effect wraps around (this view itself covers the whole screen). */
    var target: View? = null
    private val tl = IntArray(2)
    private val me = IntArray(2)
    private var ox = 0f
    private var oy = 0f
    private var cw = 0
    private var ch = 0

    /** Follow the cover's position on screen; rebuild the shapes when it moves or resizes. */
    private fun track(): Boolean {
        val tg = target ?: return false
        if (!tg.isShown || tg.width == 0 || tg.height == 0) return false
        tg.getLocationInWindow(tl)
        getLocationInWindow(me)
        val nx = (tl[0] - me[0]).toFloat()
        val ny = (tl[1] - me[1]).toFloat()
        if (nx != ox || ny != oy || tg.width != cw || tg.height != ch) {
            ox = nx; oy = ny; cw = tg.width; ch = tg.height
            build(cw, ch)
        }
        return true
    }

    private fun build(w: Int, h: Int) {
        val gold = Colors.MARK
        val clear = gold and 0x00FFFFFF
        val bright = 0xFFFFF4D6.toInt()
        shader = android.graphics.SweepGradient(
            ox + w / 2f, oy + h / 2f,
            intArrayOf(clear, gold, bright, gold, clear, clear, gold, bright, gold, clear),
            floatArrayOf(0f, 0.12f, 0.2f, 0.28f, 0.42f, 0.5f, 0.62f, 0.7f, 0.78f, 0.92f)
        )
        strokes.forEach { it.first.shader = shader }
        val inset = 6 * d
        path.reset()
        path.addRoundRect(RectF(ox + inset, oy + inset, ox + w - inset, oy + h - inset), radius, radius, android.graphics.Path.Direction.CCW)
        pm = android.graphics.PathMeasure(path, true).also { perim = it.length }
        glowPath.reset()
        glowPath.addRoundRect(RectF(ox, oy, ox + w.toFloat(), oy + h.toFloat()), radius, radius, android.graphics.Path.Direction.CCW)
        glowPm = android.graphics.PathMeasure(glowPath, true).also { glowLen = it.length }
    }

    /** Border from where the bird began to [toFrac] of a lap. */
    private fun segment(toFrac: Float, fromFrac: Float = 0f): android.graphics.Path {
        seg.reset()
        val g = glowPm ?: return seg
        val s0 = (startFrac + fromFrac) * glowLen
        val s1 = (startFrac + toFrac) * glowLen
        if (s1 <= glowLen) g.getSegment(s0, s1, seg, true)
        else if (s0 >= glowLen) g.getSegment(s0 - glowLen, s1 - glowLen, seg, true)
        else { g.getSegment(s0, glowLen, seg, true); g.getSegment(0f, s1 - glowLen, seg, true) }
        return seg
    }

    private fun unit() = (minOf(cw, ch) / (220f * d)).coerceIn(0.5f, 1.2f) * d * 1.7f

    /**
     * The songbird seen from above as it flies along the edge: head and beak in front,
     * wings beating out to the sides, forked tail, legs tucked back behind it.
     */
    private fun drawBirdTop(c: Canvas, hx: Float, hy: Float, fx: Float, fy: Float, u: Float, t: Float, alpha: Float, fold: Float = 0f) {
        if (alpha <= 0f) return
        val nx = -fy; val ny = fx
        fun X(f: Float, s: Float) = hx + (fx * f + nx * s) * u
        fun Y(f: Float, s: Float) = hy + (fy * f + ny * s) * u
        // soft golden halo
        halo.shader = android.graphics.RadialGradient(hx, hy, 34f * u, intArrayOf(a(LIGHT, 0.45f * alpha), a(GOLD, 0f)), null, android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(hx, hy, 34f * u, halo)
        // legs tucked behind, like a bird in flight
        line.strokeWidth = 1.3f * u
        line.color = a(DEEP, alpha)
        for (sd in floatArrayOf(-1.6f, 1.6f)) {
            c.drawLine(X(-9f, sd), Y(-9f, sd), X(-17f, sd * 1.2f), Y(-17f, sd * 1.2f), line)
            c.drawLine(X(-17f, sd * 1.2f), Y(-17f, sd * 1.2f), X(-19f, sd * 1.9f), Y(-19f, sd * 1.9f), line)
            c.drawLine(X(-17f, sd * 1.2f), Y(-17f, sd * 1.2f), X(-19.5f, sd * 0.8f), Y(-19.5f, sd * 0.8f), line)
        }
        // forked tail
        fill.shader = null
        fill.color = a(GOLD, alpha)
        shape.reset()
        shape.moveTo(X(-8f, -2.5f), Y(-8f, -2.5f))
        shape.lineTo(X(-21f, -6f), Y(-21f, -6f))
        shape.lineTo(X(-17f, 0f), Y(-17f, 0f))
        shape.lineTo(X(-21f, 6f), Y(-21f, 6f))
        shape.lineTo(X(-8f, 2.5f), Y(-8f, 2.5f))
        shape.close()
        c.drawPath(shape, fill)
        // wings: beat out to the sides (seen from above), feather tips swept back
        val flap = lerp(0.35f + 0.65f * kotlin.math.abs(kotlin.math.sin(t * 17f)), 0.6f, fold)
        for (side in intArrayOf(-1, 1)) {
            val tipF = -5f; val tipS = side * 21f * flap
            shape.reset()
            shape.moveTo(X(2f, side * 3f), Y(2f, side * 3f))
            shape.quadTo(X(2f, side * 14f * flap), Y(2f, side * 14f * flap), X(tipF, tipS), Y(tipF, tipS))
            shape.quadTo(X(-8f, side * 10f * flap), Y(-8f, side * 10f * flap), X(-6f, side * 3f), Y(-6f, side * 3f))
            shape.close()
            fill.shader = android.graphics.LinearGradient(X(0f, side * 3f), Y(0f, side * 3f), X(tipF, tipS), Y(tipF, tipS),
                a(YELLOW, alpha), a(GOLD, alpha), android.graphics.Shader.TileMode.CLAMP)
            c.drawPath(shape, fill)
            // feather lines
            line.strokeWidth = 0.9f * u
            line.color = a(DEEP, 0.7f * alpha)
            for (q in 1..3) {
                val g = q / 4f
                c.drawLine(X(-1f, side * 4f), Y(-1f, side * 4f), X(-1f - 5f * g, side * (4f + 15f * flap * g)), Y(-1f - 5f * g, side * (4f + 15f * flap * g)), line)
            }
        }
        // body
        fill.shader = android.graphics.RadialGradient(X(1f, 0f), Y(1f, 0f), 10f * u, intArrayOf(a(LIGHT, alpha), a(YELLOW, alpha), a(GOLD, alpha)), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.save()
        c.translate(X(-1.5f, 0f), Y(-1.5f, 0f))
        c.rotate(Math.toDegrees(kotlin.math.atan2(fy, fx).toDouble()).toFloat())
        c.drawOval(-9.5f * u, -5.5f * u, 9.5f * u, 5.5f * u, fill)
        c.restore()
        // head, beak, eyes
        fill.shader = null
        fill.color = a(YELLOW, alpha)
        c.drawCircle(X(8f, 0f), Y(8f, 0f), 4.4f * u, fill)
        fill.color = a(BEAK, alpha)
        shape.reset()
        shape.moveTo(X(11.5f, -1.4f), Y(11.5f, -1.4f)); shape.lineTo(X(16f, 0f), Y(16f, 0f)); shape.lineTo(X(11.5f, 1.4f), Y(11.5f, 1.4f)); shape.close()
        c.drawPath(shape, fill)
        glowEye(c, X(9f, -2.6f), Y(9f, -2.6f), 0.8f * u, alpha)
        glowEye(c, X(9f, 2.6f), Y(9f, 2.6f), 0.8f * u, alpha)
    }

    /**
     * The songbird in profile, banking toward you: sloped head, conical beak, one eye with a
     * glint, pale breast, long primaries on the wings, tail feathers, legs tucked back.
     */
    private fun drawBirdSide(c: Canvas, cx: Float, cy: Float, dirX: Float, dirY: Float, u: Float, t: Float, flapRate: Float, alpha: Float, fold: Float = 0f) {
        if (alpha <= 0f) return
        // local frame: forward along the flight; "up" points toward the top of the screen
        var upX = dirY; var upY = -dirX
        if (upY > 0f) { upX = -upX; upY = -upY }
        fun X(f: Float, h: Float) = cx + (dirX * f + upX * h) * u
        fun Y(f: Float, h: Float) = cy + (dirY * f + upY * h) * u
        halo.shader = android.graphics.RadialGradient(cx, cy, 40f * u, intArrayOf(a(LIGHT, 0.35f * alpha), a(GOLD, 0f)), null, android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, 40f * u, halo)

        val beat = kotlin.math.sin(t * flapRate) * (1f - fold)   // no wingbeats once folded
        fun wing(near: Boolean) {
            val ang = Math.toRadians(-15.0 + 70.0 * beat * (if (near) 1.0 else 0.85))
            val len = if (near) 27f else 23f
            // fold = 1: wings half-folded and swept back into a sharp crescent, like a swallow's swoop
            val tf = lerp(-6f + kotlin.math.cos(ang).toFloat() * -len * 0.25f, -17f, fold)
            val th = lerp(3f + kotlin.math.sin(ang).toFloat() * len, if (near) 11f else 12.5f, fold)
            // covert feathers
            shape.reset()
            shape.moveTo(X(4f, 2f), Y(4f, 2f))
            shape.quadTo(X(2f, th * 0.7f + 2f), Y(2f, th * 0.7f + 2f), X(tf, th), Y(tf, th))
            shape.quadTo(X(-6f, th * 0.45f), Y(-6f, th * 0.45f), X(-7f, 1f), Y(-7f, 1f))
            shape.close()
            fill.shader = android.graphics.LinearGradient(X(0f, 2f), Y(0f, 2f), X(tf, th), Y(tf, th),
                a(if (near) YELLOW else GOLD, alpha * (if (near) 1f else 0.8f)), a(if (near) GOLD else DEEP, alpha * (if (near) 1f else 0.8f)),
                android.graphics.Shader.TileMode.CLAMP)
            c.drawPath(shape, fill)
            // separated primary feathers at the wingtip
            fill.shader = null
            fill.color = a(if (near) GOLD else DEEP, alpha * (if (near) 1f else 0.8f))
            for (q in 0 until 5) {
                val spread = (q - 2) * 0.12f
                val px = tf - 2f - q * 1.6f
                val ph = th + kotlin.math.sign(th - 3f) * (2.5f - kotlin.math.abs(q - 2f) * 0.6f)
                shape.reset()
                shape.moveTo(X(tf + 1.5f - q * 1.5f, th * (0.85f + spread)), Y(tf + 1.5f - q * 1.5f, th * (0.85f + spread)))
                shape.lineTo(X(px - 4f, ph), Y(px - 4f, ph))
                shape.lineTo(X(tf - 1f - q * 1.5f, th * (0.8f + spread)), Y(tf - 1f - q * 1.5f, th * (0.8f + spread)))
                shape.close()
                c.drawPath(shape, fill)
            }
        }
        wing(near = false)                                   // far wing, behind the body

        // tail feathers
        fill.shader = null
        fill.color = a(DEEP, alpha)
        for (q in 0 until 3) {
            val h0 = -0.5f + q * 1.2f
            shape.reset()
            shape.moveTo(X(-10f, h0 + 1.2f), Y(-10f, h0 + 1.2f))
            shape.lineTo(X(-25f, h0 * 1.8f - 1f), Y(-25f, h0 * 1.8f - 1f))
            shape.lineTo(X(-24f, h0 * 1.8f + 1.6f), Y(-24f, h0 * 1.8f + 1.6f))
            shape.lineTo(X(-10f, h0 - 0.8f), Y(-10f, h0 - 0.8f))
            shape.close()
            c.drawPath(shape, fill)
        }
        // legs tucked back under the tail
        line.strokeWidth = 1.2f * u
        line.color = a(DEEP, alpha)
        c.drawLine(X(-3f, -4f), Y(-3f, -4f), X(-10f, -5.5f), Y(-10f, -5.5f), line)
        c.drawLine(X(-1f, -4.2f), Y(-1f, -4.2f), X(-8f, -6f), Y(-8f, -6f), line)

        // body: rounded back, full pale breast
        shape.reset()
        shape.moveTo(X(9f, 2.5f), Y(9f, 2.5f))
        shape.cubicTo(X(3f, 6f), Y(3f, 6f), X(-8f, 4f), Y(-8f, 4f), X(-12f, 1f), Y(-12f, 1f))
        shape.cubicTo(X(-9f, -3f), Y(-9f, -3f), X(-2f, -6f), Y(-2f, -6f), X(6f, -4f), Y(6f, -4f))
        shape.cubicTo(X(9f, -3f), Y(9f, -3f), X(10f, 0f), Y(10f, 0f), X(9f, 2.5f), Y(9f, 2.5f))
        shape.close()
        fill.shader = android.graphics.LinearGradient(X(0f, 6f), Y(0f, 6f), X(0f, -6f), Y(0f, -6f),
            intArrayOf(a(GOLD, alpha), a(YELLOW, alpha), a(LIGHT, alpha)), floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawPath(shape, fill)
        // head with a sloped forehead
        shape.reset()
        shape.moveTo(X(6f, 4.2f), Y(6f, 4.2f))
        shape.cubicTo(X(9f, 7.2f), Y(9f, 7.2f), X(13.5f, 6f), Y(13.5f, 6f), X(14f, 2.8f), Y(14f, 2.8f))
        shape.cubicTo(X(14f, 0f), Y(14f, 0f), X(10f, -1f), Y(10f, -1f), X(7f, 0.5f), Y(7f, 0.5f))
        shape.close()
        fill.shader = android.graphics.LinearGradient(X(10f, 7f), Y(10f, 7f), X(10f, -1f), Y(10f, -1f),
            a(GOLD, alpha), a(YELLOW, alpha), android.graphics.Shader.TileMode.CLAMP)
        c.drawPath(shape, fill)
        // conical beak
        fill.shader = null
        fill.color = a(BEAK, alpha)
        shape.reset()
        shape.moveTo(X(13.6f, 4f), Y(13.6f, 4f)); shape.lineTo(X(19f, 2.6f), Y(19f, 2.6f)); shape.lineTo(X(13.6f, 1.6f), Y(13.6f, 1.6f)); shape.close()
        c.drawPath(shape, fill)
        line.strokeWidth = 0.5f * u; line.color = a(DEEP, alpha)
        c.drawLine(X(13.8f, 2.8f), Y(13.8f, 2.8f), X(18.5f, 2.6f), Y(18.5f, 2.6f), line)
        // glowing white eye, like a magic creature
        glowEye(c, X(11.2f, 4f), Y(11.2f, 4f), 1.2f * u, alpha)

        wing(near = true)                                    // near wing, over the body
    }

    private fun lerp(a0: Float, b0: Float, f: Float) = a0 + (b0 - a0) * f.coerceIn(0f, 1f)

    private fun glowEye(c: Canvas, x: Float, y: Float, r: Float, alpha: Float) {
        val tw = 0.85f + 0.15f * kotlin.math.sin(android.os.SystemClock.uptimeMillis() / 90f)
        halo.shader = android.graphics.RadialGradient(x, y, r * 5f,
            intArrayOf(a(0xFFFFFFFF.toInt(), 0.75f * alpha * tw), a(0xFFFFF8E0.toInt(), 0.25f * alpha * tw), a(0xFFFFFFFF.toInt(), 0f)),
            floatArrayOf(0f, 0.35f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r * 5f, halo)
        fill.shader = null
        fill.color = a(0xFFFFFFFF.toInt(), alpha)
        c.drawCircle(x, y, r, fill)
    }

    private fun spawnSparkles(x: Float, y: Float, n: Int, speed: Float, spread: Float, dirX: Float = 0f, dirY: Float = 0f) {
        repeat(n) {
            val ang = rnd.nextFloat() * 6.2832f
            val sp = speed * (0.3f + rnd.nextFloat()) * d
            val life = 0.5f + rnd.nextFloat() * 0.6f
            sparkles.add(Sparkle(x, y, kotlin.math.cos(ang) * sp * spread + dirX * sp, kotlin.math.sin(ang) * sp * spread + dirY * sp, life, life, (1.4f + rnd.nextFloat() * 2.4f) * d))
        }
    }

    /** Twinkling four-point glitter. */
    private fun drawSparkles(c: Canvas, dt: Float) {
        val it = sparkles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.life <= 0f) { it.remove(); continue }
            p.x += p.vx * dt; p.y += p.vy * dt
            val k = p.life / p.max
            val tw = 0.6f + 0.4f * kotlin.math.sin(p.life * 30f)
            val r = p.size * (0.6f + 0.6f * k)
            line.strokeWidth = r * 0.45f
            line.color = a(if (k > 0.5f) LIGHT else YELLOW, k * tw)
            c.drawLine(p.x - r * 2f, p.y, p.x + r * 2f, p.y, line)
            c.drawLine(p.x, p.y - r * 2f, p.x, p.y + r * 2f, line)
            fill.shader = null
            fill.color = a(LIGHT, k)
            c.drawCircle(p.x, p.y, r * 0.55f, fill)
        }
    }

    override fun onDraw(c: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = ((now - lastFrame) / 1000f).coerceIn(0f, 0.05f)
        lastFrame = now
        val t = (now - introStart) / 1000f
        val intro = birdEnabled && active && t < lapSecs + exitSecs
        if (!intro) level += ((if (active) 1f else 0f) - level) * 0.04f
        if (level < 0.01f && sparkles.isEmpty()) { level = 0f; return }

        angle = (angle - 132f * dt) % 360f
        if (paused || !track()) { postInvalidateOnAnimation(); return }
        m.setRotate(angle, ox + cw / 2f, oy + ch / 2f)
        shader?.setLocalMatrix(m)
        rect.set(ox, oy, ox + cw.toFloat(), oy + ch.toFloat())
        val u = unit()
        val pmm = pm
        // dim the cover while the bird performs, so it stands out
        if (intro) {
            val total = lapSecs + exitSecs
            val dim = when {
                t < 0.12f -> t / 0.12f
                t > total - 0.3f -> ((total - t) / 0.3f).coerceIn(0f, 1f)
                else -> 1f
            }
            dimPaint.color = a(0xFF000000.toInt(), 0.5f * dim)
            c.drawRoundRect(rect, radius, radius, dimPaint)
        }

        if (intro && t < lapSecs && pmm != null) {
            // 1) one steady lap: the golden border appears right behind the bird
            val lap = t / lapSecs
            val border = segment(lap)
            strokes.forEach { (p, al) -> p.alpha = (al * 255).toInt(); c.drawPath(border, p) }
            for (q in 0 until 3) {
                trail.strokeWidth = (4f + q * 3f) * d
                trail.color = a(LIGHT, 0.2f + q * 0.2f)
                c.drawPath(segment(lap, (lap - 0.12f + q * 0.035f).coerceAtLeast(0f)), trail)
            }
            pmm.getPosTan((perim * (startFrac + lap)) % perim, pos, tan)
            drawBirdTop(c, pos[0], pos[1], tan[0], tan[1], u, t, 1f)
            spawnSparkles(pos[0], pos[1], 2, 40f, 0.6f, -tan[0], -tan[1])
        } else {
            // 2) the finished border keeps glowing
            strokes.forEach { (p, al) ->
                p.alpha = (al * level * 255).toInt()
                c.drawRoundRect(rect, radius, radius, p)
            }
            // 3) no stop: the bird carries on, dips with its weight, then powers out of
            //    the screen toward you, speeding up all the way
            if (intro && pmm != null) {
                val x = ((t - lapSecs) / exitSecs).coerceIn(0f, 1f)
                pmm.getPosTan((perim * startFrac) % perim, pos, tan)
                val p0x = pos[0]; val p0y = pos[1]
                val v = perim / 1.1f * exitSecs   // fly-out shape tuned and kept as it was
                val c1x = p0x + tan[0] * v * 0.3f; val c1y = p0y + tan[1] * v * 0.3f
                val ex = ox + cw * 0.9f; val ey = oy + ch * 0.45f   // off toward the right
                val c2x = ex + (c1x - ex) * 0.3f; val c2y = ey + (c1y - ey) * 0.3f + ch * 0.25f
                // progress along the curve: keeps its lap speed at first, then accelerates
                val pr = 0.3f * x + 0.7f * x * x * x
                val s = 1f - pr
                val bx = s * s * s * p0x + 3 * s * s * pr * c1x + 3 * s * pr * pr * c2x + pr * pr * pr * ex
                var by = s * s * s * p0y + 3 * s * s * pr * c1y + 3 * s * pr * pr * c2y + pr * pr * pr * ey
                by += ch * 0.06f * kotlin.math.sin(Math.PI.toFloat() * x) * (1f - x)    // sags under its own weight
                var dx = 3 * s * s * (c1x - p0x) + 6 * s * pr * (c2x - c1x) + 3 * pr * pr * (ex - c2x)
                var dy = 3 * s * s * (c1y - p0y) + 6 * s * pr * (c2y - c1y) + 3 * pr * pr * (ey - c2y)
                val dl = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(0.001f)
                dx /= dl; dy /= dl
                val turn = (x / 0.35f).coerceIn(0f, 1f)
                val grow = 1f + 11f * x * x * x                      // rushes at you faster and faster
                val fade = if (x < 0.78f) 1f else (1f - (x - 0.78f) / 0.22f).coerceIn(0f, 1f)
                val fold = (x / 0.22f).coerceIn(0f, 1f)              // wings sweep back (swallow swoop), no flapping
                // speed streaks trailing behind the diving bird
                if (x > 0.1f) {
                    line.strokeWidth = 1.6f * d * (1f + grow * 0.15f)
                    for (q in -2..2) {
                        val off = q * 5f * u * 0.9f * grow
                        val len = (30f + 12f * (2 - kotlin.math.abs(q))) * u * 0.9f * grow * (0.4f + x)
                        val sx0 = bx - dx * 14f * u * 0.9f * grow + (-dy) * off
                        val sy0 = by - dy * 14f * u * 0.9f * grow + dx * off
                        line.shader = android.graphics.LinearGradient(sx0, sy0, sx0 - dx * len, sy0 - dy * len,
                            a(LIGHT, 0.55f * fade), a(GOLD, 0f), android.graphics.Shader.TileMode.CLAMP)
                        c.drawLine(sx0, sy0, sx0 - dx * len, sy0 - dy * len, line)
                    }
                    line.shader = null
                }
                drawBirdTop(c, bx, by, dx, dy, u * (1f + 0.4f * turn), t, (1f - turn) * fade, fold)
                drawBirdSide(c, bx, by, dx, dy, u * 0.9f * grow, t, 17f, turn * fade, fold)
                if (x < 0.7f) spawnSparkles(bx, by, 2, 40f, 0.6f, -dx, -dy)
                if (!burst && x > 0.8f) {
                    burst = true
                    spawnSparkles(bx, by, 90, 280f, 1f)
                }
                if (x > 0.72f) {
                    val fx = (x - 0.72f) / 0.28f
                    val r = (maxOf(width, height) * (0.25f + 0.7f * fx)).coerceAtLeast(1f)
                    halo.shader = android.graphics.RadialGradient(bx, by, r, intArrayOf(a(LIGHT, 0.6f * (1f - fx)), a(YELLOW, 0.25f * (1f - fx)), a(GOLD, 0f)), floatArrayOf(0f, 0.4f, 1f), android.graphics.Shader.TileMode.CLAMP)
                    c.drawCircle(bx, by, r, halo)
                }
            }
        }
        drawSparkles(c, dt)
        postInvalidateOnAnimation()
    }
}

/** Little bouncing bars that show a song is playing; they settle when paused. */
class EqualizerView(context: Context, private val isPlaying: () -> Boolean) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.INK }
    private val r = RectF()
    private val speeds = floatArrayOf(7.1f, 9.3f, 5.7f, 8.2f)
    private val phases = floatArrayOf(0f, 1.7f, 3.1f, 4.4f)
    private var level = 0f

    override fun onDraw(c: Canvas) {
        val playingNow = isPlaying()
        level += ((if (playingNow) 1f else 0f) - level) * 0.15f
        val n = speeds.size
        val gap = width * 0.12f
        val bw = (width - gap * (n - 1)) / n
        val t = android.os.SystemClock.uptimeMillis() / 1000f
        for (i in 0 until n) {
            val wave = (kotlin.math.sin(t * speeds[i] + phases[i]) + 1f) / 2f
            val frac = 0.22f + level * (0.78f * wave)
            val h = height * frac
            val x = i * (bw + gap)
            r.set(x, height - h, x + bw, height.toFloat())
            c.drawRoundRect(r, bw / 2, bw / 2, paint)
        }
        if (isAttachedToWindow && (playingNow || level > 0.02f)) postInvalidateDelayed(33)
        else if (isAttachedToWindow) postInvalidateDelayed(300)
    }
}

/** Smaller text that sits vertically centered next to a bigger letter (not on its baseline). */
class CenteredSmallSpan(private val small: Float, private val big: Float) : android.text.style.MetricAffectingSpan() {
    private fun apply(tp: android.text.TextPaint) {
        val asc = tp.ascent()                 // at the base size (negative)
        val shift = asc * 0.72f * (big - small) / 2f   // ~cap height difference, halved
        tp.textSize = tp.textSize * small
        tp.baselineShift += shift.toInt()
    }
    override fun updateDrawState(tp: android.text.TextPaint) = apply(tp)
    override fun updateMeasureState(tp: android.text.TextPaint) = apply(tp)
}

/**
 * App fonts. Lora (serif) for the important things: song names, loop names, section titles.
 * The phone's regular sans-serif for everything else (buttons, chips, times, search).
 */
object Fonts {
    var regular: android.graphics.Typeface = android.graphics.Typeface.DEFAULT
    var bold: android.graphics.Typeface = android.graphics.Typeface.DEFAULT_BOLD
    var serif: android.graphics.Typeface = android.graphics.Typeface.SERIF
    var serifBold: android.graphics.Typeface = android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD)
    fun init(ctx: Context) {
        try {
            val family = ctx.resources.getFont(R.font.serif)
            serif = android.graphics.Typeface.create(family, android.graphics.Typeface.NORMAL)
            serifBold = android.graphics.Typeface.create(family, android.graphics.Typeface.BOLD)
            // words in Lora everywhere; numbers get swapped to sans-serif (see mixDigits)
            regular = serif
            bold = serifBold
        } catch (e: Exception) { }
    }
}

/** Draws its text in the phone's sans-serif (keeps bold if the text around it is bold). */
class SansSpan : android.text.style.MetricAffectingSpan() {
    private fun apply(tp: android.text.TextPaint) {
        val wasBold = tp.typeface?.isBold == true || tp.isFakeBoldText
        tp.typeface = if (wasBold) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        tp.isFakeBoldText = false
    }
    override fun updateDrawState(tp: android.text.TextPaint) = apply(tp)
    override fun updateMeasureState(tp: android.text.TextPaint) = apply(tp)
}

// numbers, including signs and halves: 1:02.3  45%  +½  −½
private val DIGITS = Regex("[+\u2212-]?[0-9\u00BD][0-9:.,%\u00BD]*")

/** Marks names (songs, loops, chapters, playlists): their numbers stay in Lora. */
class KeepFontSpan

fun keepFont(text: CharSequence): CharSequence =
    android.text.SpannableString(text).apply { setSpan(KeepFontSpan(), 0, length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE) }

/** Same text, with the app's own numbers (times, percentages, ½ nudges) in sans-serif; names are left alone. */
fun mixDigits(text: CharSequence?): CharSequence? {
    if (text == null || text.none { it.isDigit() || it == '\u00BD' }) return text
    val sb = android.text.SpannableStringBuilder(text)
    val kept = sb.getSpans(0, sb.length, KeepFontSpan::class.java).map { sb.getSpanStart(it) until sb.getSpanEnd(it) }
    DIGITS.findAll(text).forEach { m ->
        if (kept.none { m.range.first in it }) {
            sb.setSpan(SansSpan(), m.range.first, m.range.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    return sb
}

object Colors {
    // Calm dark theme: soft greys, white for "on", muted clay for A/B. Red only on the seek bar.
    const val BG = 0xFF121212.toInt()
    const val PANEL = 0xFF1E1E1E.toInt()
    const val KEY = 0xFF2A2A2A.toInt()
    const val CARD_ON = 0xFF3A3A3A.toInt()   // the song that's playing
    const val INK = 0xFFECECEC.toInt()
    const val DIM = 0xFF9A9A9A.toInt()
    const val ACC = 0xFFECECEC.toInt()       // "on" state: soft white (loop on, selected chip)
    const val ACC_INK = 0xFF161616.toInt()   // text/icons on the soft white
    const val SET = 0xFFB4B4B4.toInt()       // A/B marked but not looping: a softer, dimmer white
    const val MARK = 0xFFD9BC6A.toInt()      // light gold: A/B once set, active loop, A/B on the bar, saved loop
    const val MARK_DARK = 0xFF3B3322.toInt() // dark gold: A/B not set yet, loop chips and rows
    const val MARK_INK = 0xFF231A05.toInt()  // text/icons on light gold
    const val DANGER = 0xFF33262A.toInt()
    const val RED = 0xFFFF0033.toInt()
    const val GOLD = MARK
    const val GOLD_INK = MARK_INK       // YouTube red: seek bar only
}

/**
 * Media controls: the notification and lock-screen player.
 * The activity fills in the state; the notification buttons send actions back.
 */
object MediaHub {
    var session: android.media.session.MediaSession? = null
    var title = ""
    var playing = false
    var loopOn = false
    var art: android.graphics.Bitmap? = null
    var onAction: ((String) -> Unit)? = null
    var onSeek: ((Float) -> Unit)? = null
    var serviceUp = false
    private var wake: PowerManager.WakeLock? = null

    const val CHANNEL = "play"

    fun channel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Playback controls", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
        })
    }

    /** Keep the CPU awake only while music actually plays. */
    fun holdWake(ctx: Context, on: Boolean) {
        if (on && wake == null) {
            wake = ctx.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "youtubelooper:play")
                .apply { acquire(4 * 60 * 60 * 1000L) }
        } else if (!on) {
            wake?.let { if (it.isHeld) it.release() }
            wake = null
        }
    }

    private fun action(ctx: Context, name: String, code: Int) = PendingIntent.getService(
        ctx, code, Intent(ctx, PlaybackService::class.java).setAction(name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun build(ctx: Context): Notification {
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        fun act(icon: Int, label: String, name: String, code: Int) =
            Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(ctx, icon), label, action(ctx, name, code)).build()
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title.ifBlank { "LoopTube" })
            .setContentText(if (loopOn) "Looping A to B" else "LoopTube")
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .setShowWhen(false)
            .addAction(act(R.drawable.ic_rew10, "Back 10 seconds", "rew", 1))
            .addAction(
                if (playing) act(R.drawable.ic_pause, "Pause", "toggle", 2)
                else act(R.drawable.ic_play, "Play", "toggle", 2)
            )
            .addAction(act(R.drawable.ic_ff10, "Forward 10 seconds", "ff", 3))
            .addAction(act(if (loopOn) R.drawable.ic_loop_on else R.drawable.ic_loop_off, "Loop", "loop", 4))
        art?.let { b.setLargeIcon(it) }
        val style = Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2)
        session?.let { style.setMediaSession(it.sessionToken) }
        b.setStyle(style)
        return b.build()
    }

    fun repost(ctx: Context) {
        if (!serviceUp) return
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(1, build(ctx))
        } catch (e: Exception) { }
    }
}

/** Keeps playback alive in the background and shows the media controls. */
class PlaybackService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        MediaHub.channel(this)
        val n = MediaHub.build(this)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, n)
        }
        MediaHub.serviceUp = true
        intent?.action?.let { a -> if (a in setOf("rew", "ff", "toggle", "loop")) Engine.act(a) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        MediaHub.serviceUp = false
        MediaHub.holdWake(this, false)
        super.onDestroy()
    }
}
