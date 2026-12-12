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
        isFakeBoldText = true
    }

    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.PANEL }
    private val played = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FF0033 }
    private val zone = Paint().apply { color = 0x45D9BC6A }
    private val edge = Paint().apply { color = Colors.MARK }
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
    var active = false
        set(v) {
            if (v && !field) {
                val now = android.os.SystemClock.uptimeMillis()
                introStart = now
                lastFrame = now
                level = 1f            // no fade-in: it's already flying when the loop starts
                embers.clear()
            }
            if (field != v) { field = v; invalidate() }
        }
    private val d = resources.displayMetrics.density
    private val radius = 20 * d
    private var angle = 0f
    private var level = 0f
    private var introStart = 0L
    private var lastFrame = 0L
    private val flySecs = 1.1f      // the phoenix's one lap
    private val fadeSecs = 0.6f     // dragon fades as the steady glow takes over
    private val rect = RectF()
    private val m = android.graphics.Matrix()
    private val strokes = listOf(22f to 0.10f, 15f to 0.18f, 9f to 0.32f, 4f to 1f).map { (w, a) ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = w * d } to a
    }
    private var shader: android.graphics.SweepGradient? = null

    // dragon
    private val path = android.graphics.Path()
    private var pm: android.graphics.PathMeasure? = null
    private var perim = 0f
    private val pos = FloatArray(2)
    private val tan = FloatArray(2)
    private val fire = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private class Ember(var x: Float, var y: Float, val vx: Float, val vy: Float, var life: Float, val size: Float)
    private val embers = ArrayList<Ember>()
    private val rnd = java.util.Random()
    private val glowPath = android.graphics.Path()
    private var glowPm: android.graphics.PathMeasure? = null
    private var glowLen = 0f
    private val seg = android.graphics.Path()
    private val hot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private var burst = false
    private val startFrac = 0.1f
    private val exitSecs = 0.75f

    /** The part of the border from where the phoenix began to fraction [to] of a lap. */
    private fun segment(toFrac: Float, fromFrac: Float = 0f): android.graphics.Path {
        seg.reset()
        val g = glowPm ?: return seg
        val a = (startFrac + fromFrac) * glowLen
        val b = (startFrac + toFrac) * glowLen
        if (b <= glowLen) g.getSegment(a, b, seg, true)
        else if (a >= glowLen) g.getSegment(a - glowLen, b - glowLen, seg, true)
        else { g.getSegment(a, glowLen, seg, true); g.getSegment(0f, b - glowLen, seg, true) }
        return seg
    }
    private val argb = android.animation.ArgbEvaluator()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val gold = Colors.MARK
        val clear = gold and 0x00FFFFFF
        val bright = 0xFFFFF4D6.toInt()
        shader = android.graphics.SweepGradient(
            w / 2f, h / 2f,
            intArrayOf(clear, gold, bright, gold, clear, clear, gold, bright, gold, clear),
            floatArrayOf(0f, 0.12f, 0.2f, 0.28f, 0.42f, 0.5f, 0.62f, 0.7f, 0.78f, 0.92f)
        )
        strokes.forEach { it.first.shader = shader }
        // flight path just inside the edge, counter-clockwise
        val inset = 9 * d
        path.reset()
        path.addRoundRect(RectF(inset, inset, w - inset, h - inset), radius, radius, android.graphics.Path.Direction.CCW)
        pm = android.graphics.PathMeasure(path, true).also { perim = it.length }
        glowPath.reset()
        glowPath.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, android.graphics.Path.Direction.CCW)
        glowPm = android.graphics.PathMeasure(glowPath, true).also { glowLen = it.length }
    }

    /** colour along the flame: white-hot head -> yellow -> orange -> deep red tail */
    private fun flameColor(u: Float, alpha: Float): Int {
        val stops = intArrayOf(0xFFFFF7D6.toInt(), 0xFFFFD24A.toInt(), 0xFFFF8C1A.toInt(), 0xFFFF3B1F.toInt(), 0xFFB0102A.toInt())
        val f = (u.coerceIn(0f, 1f) * (stops.size - 1))
        val i = f.toInt().coerceAtMost(stops.size - 2)
        val c = argb.evaluate(f - i, stops[i], stops[i + 1]) as Int
        return (c and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)
    }

    private fun dot(c: Canvas, x: Float, y: Float, r: Float, u: Float, a: Float) {
        fire.color = flameColor(u, a * 0.25f); c.drawCircle(x, y, r * 1.8f, fire)
        fire.color = flameColor(u, a); c.drawCircle(x, y, r, fire)
    }

    /** The phoenix seen from the front, wings spread, as if flying straight at you. */
    private fun drawPhoenixFront(c: Canvas, cx: Float, cy: Float, u: Float, t: Float, a: Float) {
        if (a <= 0f) return
        val flap = kotlin.math.sin(t * 16f) * 22f
        // tail feathers hanging below, fanned
        for (j in 0 until 5) {
            val ang = Math.toRadians(90.0 + (j - 2) * 15.0)
            for (q in 1..10) {
                val g = q / 10f
                val len = 44f * g
                val wob = kotlin.math.sin(g * 8f - t * 14f + j) * 3f * g
                val x = cx + (kotlin.math.cos(ang).toFloat() * len + wob) * u
                val y = cy + (12f + kotlin.math.sin(ang).toFloat() * len) * u
                dot(c, x, y, (4f - g * 2.6f) * u, 0.2f + g * 0.75f, (1f - g * 0.6f) * a)
            }
        }
        // wings spread left and right, beating up and down
        for (side in intArrayOf(-1, 1)) {
            for (j in 0 until 7) {
                val deg = (-30.0 + j * 13.0 + flap)
                val ang = Math.toRadians(deg)
                val len = 46f - j * 2.5f
                for (q in 1..10) {
                    val g = q / 10f
                    val x = cx + side * (7f + kotlin.math.cos(ang).toFloat() * len * g) * u
                    val y = cy + (-4f + kotlin.math.sin(ang).toFloat() * len * g) * u
                    dot(c, x, y, (5.2f - g * 3.8f) * u, 0.12f + g * 0.78f, (1f - g * 0.5f) * 0.9f * a)
                }
            }
        }
        // body
        for (q in 0..6) {
            val g = q / 6f
            dot(c, cx, cy + (-8f + g * 20f) * u, (7f - g * 3f) * u, 0.05f + g * 0.3f, a)
        }
        // crest
        for (q in 0 until 3) {
            val ang = Math.toRadians(-90.0 + (q - 1) * 22.0 + kotlin.math.sin(t * 22f + q) * 8.0)
            for (g in 1..4) {
                val l = 4f + g * 2.5f
                dot(c, cx + kotlin.math.cos(ang).toFloat() * l * u, cy + (-16f + kotlin.math.sin(ang).toFloat() * l) * u, (2.6f - g * 0.45f) * u, 0.3f, 0.9f * a)
            }
        }
        // head, eyes, little beak pointing at you
        dot(c, cx, cy - 15f * u, 6.2f * u, 0f, a)
        fire.color = (0x00FFFFFF and 0xFFFFFF) or ((a * 255).toInt() shl 24)
        c.drawCircle(cx - 2.3f * u, cy - 16f * u, 1.1f * u, fire)
        c.drawCircle(cx + 2.3f * u, cy - 16f * u, 1.1f * u, fire)
        fire.color = flameColor(0.25f, a)
        val beak = android.graphics.Path().apply {
            moveTo(cx - 1.8f * u, cy - 13.5f * u); lineTo(cx, cy - 9.5f * u); lineTo(cx + 1.8f * u, cy - 13.5f * u); close()
        }
        c.drawPath(beak, fire)
        headPaint.shader = android.graphics.RadialGradient(
            cx, cy, 60f * u,
            intArrayOf(flameColor(0f, 0.5f * a), flameColor(0.35f, 0.25f * a), flameColor(0.7f, 0f)),
            floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, 60f * u, headPaint)
    }

    /** A flaming phoenix flying along the border: sweeping wings, crest, long flowing tail. */
    private fun drawPhoenix(
        c: Canvas, headDist: Float, t: Float, fade: Float,
        free: FloatArray? = null, sizeMul: Float = 1f, tailFade: Float = fade, spark: Boolean = true
    ) {
        val pmm = pm ?: return
        if (perim <= 0f || fade <= 0f) return
        // bigger bird: about 1.7x the old size
        val k = (minOf(width, height) / (220f * d)).coerceIn(0.5f, 1.2f) * d * 1.7f * sizeMul
        fun wrap(x: Float) = ((x % perim) + perim) % perim

        // tail: four flowing streamers that fan out and ripple behind the bird
        val tailLen = perim * 0.36f
        val steps = 46
        for (i in 0 until 4) {
            for (j in steps downTo 1) {
                val u = j / steps.toFloat()
                pmm.getPosTan(wrap(headDist - 14f * k - u * tailLen), pos, tan)
                val nx = -tan[1]; val ny = tan[0]
                val spread = (i - 1.5f) * 7f * k * u
                val ripple = kotlin.math.sin(u * 11f - t * 15f + i * 1.3f) * 6f * k * u
                val off = spread + ripple
                val flick = 1f + 0.15f * kotlin.math.sin(t * 40f + j + i * 5f)
                val r = (4.2f * Math.pow((1f - u).toDouble(), 0.6).toFloat() + 0.8f) * k * flick
                dot(c, pos[0] + nx * off, pos[1] + ny * off, r, 0.15f + u * 0.85f, Math.pow((1f - u).toDouble(), 1.1).toFloat() * tailFade)
            }
            // a bright "eye" feather at the end of each streamer
            pmm.getPosTan(wrap(headDist - 14f * k - tailLen), pos, tan)
            val off = (i - 1.5f) * 7f * k + kotlin.math.sin(11f - t * 15f + i * 1.3f) * 6f * k
            dot(c, pos[0] - tan[1] * off, pos[1] + tan[0] * off, 2.6f * k, 0.25f, 0.55f * tailFade)
        }

        // the bird itself, drawn in its own frame: forward along the path
        pmm.getPosTan(wrap(headDist), pos, tan)
        val hx = free?.get(0) ?: pos[0]; val hy = free?.get(1) ?: pos[1]
        val fx = free?.get(2) ?: tan[0]; val fy = free?.get(3) ?: tan[1]          // forward
        val nx = -fy; val ny = fx                 // sideways
        fun px(f: Float, sd: Float) = hx + (fx * f + nx * sd) * k
        fun py(f: Float, sd: Float) = hy + (fy * f + ny * sd) * k

        // wings: six flame feathers each side, sweeping gracefully
        val flap = 0.5f + 0.5f * kotlin.math.sin(t * 9f)
        for (side in intArrayOf(-1, 1)) {
            for (j in 0 until 6) {
                val phi = Math.toRadians((38.0 + 52.0 * flap) - j * 9.0)
                val bx = -kotlin.math.cos(phi).toFloat()       // backward component
                val bs = kotlin.math.sin(phi).toFloat() * side // outward component
                val len = 36f - j * 3.5f
                for (q in 1..9) {
                    val g = q / 9f
                    val f = -4f + bx * len * g
                    val sd = bs * len * g
                    dot(c, px(f, sd), py(f, sd), (5f - g * 3.6f) * k / d * d, 0.15f + g * 0.75f, (1f - g * 0.55f) * 0.85f * fade)
                }
            }
        }
        // body
        for (q in 0..6) {
            val g = q / 6f
            dot(c, px(-g * 16f, 0f), py(-g * 16f, 0f), (6.5f - g * 3.5f) * k, 0.05f + g * 0.3f, fade)
        }
        // crest: three flicking flames on the head
        for (q in 0 until 3) {
            val a = (q - 1) * 0.5f + kotlin.math.sin(t * 22f + q) * 0.15f
            val f = 4f - 6f * kotlin.math.cos(a).toFloat()
            val sd = 7f * kotlin.math.sin(a).toFloat()
            dot(c, px(f, sd), py(f, sd), 2.2f * k, 0.35f, 0.9f * fade)
        }
        // head and beak
        dot(c, px(5f, 0f), py(5f, 0f), 4.6f * k, 0f, fade)
        fire.color = flameColor(0.2f, fade)
        val beak = android.graphics.Path().apply {
            moveTo(px(8f, -2.2f), py(8f, -2.2f)); lineTo(px(15f, 0f), py(15f, 0f)); lineTo(px(8f, 2.2f), py(8f, 2.2f)); close()
        }
        c.drawPath(beak, fire)
        // glow around the whole bird
        headPaint.shader = android.graphics.RadialGradient(
            hx, hy, 34f * k,
            intArrayOf(flameColor(0f, 0.55f * fade), flameColor(0.35f, 0.3f * fade), flameColor(0.7f, 0f)),
            floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        c.drawCircle(hx, hy, 34f * k, headPaint)
        // sparks shed from the wings
        if (spark && fade > 0.3f) repeat(3) {
            val sp = (20f + rnd.nextFloat() * 45f) * d
            val side = (rnd.nextFloat() - 0.5f) * 2f
            embers.add(Ember(hx, hy,
                -fx * sp + nx * side * 50f * d,
                -fy * sp + ny * side * 50f * d,
                0.5f + rnd.nextFloat() * 0.6f, (1.2f + rnd.nextFloat() * 2f) * d))
        }
    }

    private fun drawEmbers(c: Canvas, dt: Float) {
        val it = embers.iterator()
        while (it.hasNext()) {
            val e = it.next()
            e.life -= dt
            if (e.life <= 0f) { it.remove(); continue }
            e.x += e.vx * dt
            e.y += e.vy * dt
            fire.color = flameColor(1f - e.life, e.life)
            c.drawCircle(e.x, e.y, e.size, fire)
        }
    }

    override fun onDraw(c: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = ((now - lastFrame) / 1000f).coerceIn(0f, 0.05f)
        lastFrame = now
        val t = (now - introStart) / 1000f
        val flying = active && t < flySecs + exitSecs
        if (!flying) level += ((if (active) 1f else 0f) - level) * 0.04f
        if (level < 0.01f && embers.isEmpty()) { level = 0f; return }

        angle = (angle - 132f * dt) % 360f
        m.setRotate(angle, width / 2f, height / 2f)
        shader?.setLocalMatrix(m)
        rect.set(0f, 0f, width.toFloat(), height.toFloat())

        if (flying && t < flySecs) {
            // 1) the phoenix flies one lap and the border it leaves behind becomes the glow
            val e = (t / flySecs).coerceIn(0f, 1f)
            val lap = 1f - (1f - e) * (1f - e)            // full speed at once, glides to the finish
            val path = segment(lap)
            strokes.forEach { (p, a) -> p.alpha = (a * 255).toInt(); c.drawPath(path, p) }
            // freshly burned edge right behind the bird: hotter, cooling into gold
            for (q in 0 until 4) {
                val from = (lap - 0.16f + q * 0.04f).coerceAtLeast(0f)
                hot.strokeWidth = (5f + q * 2.5f) * d
                hot.color = flameColor(0.65f - q * 0.15f, 0.25f + q * 0.18f)
                c.drawPath(segment(lap, from), hot)
            }
            burst = false
            drawPhoenix(c, perim * startFrac + lap * perim, t, 1f)
        } else {
            // 2) steady glow: the closed border the phoenix just drew, still turning slowly
            strokes.forEach { (p, a) ->
                p.alpha = (a * level * 255).toInt()
                c.drawRoundRect(rect, radius, radius, p)
            }
            // 3) the exit: the phoenix swoops to the middle, turns to face you
            //    and flies straight out of the screen, bursting into sparks as it passes
            if (flying) {
                val x = ((t - flySecs) / exitSecs).coerceIn(0f, 1f)
                val pmm = pm
                if (pmm != null && x < 1f) {
                    val cx = width / 2f; val cy = height / 2f
                    val base = (minOf(width, height) / (220f * d)).coerceIn(0.5f, 1.2f) * d * 1.7f
                    val turn = 0.3f   // first 30%: swoop in from the edge while turning
                    if (x < turn) {
                        val g = x / turn
                        pmm.getPosTan(((perim * startFrac) % perim), pos, tan)
                        val sx = pos[0]; val sy = pos[1]
                        val e2 = g * g * (3f - 2f * g)
                        val bx = sx + (cx - sx) * e2
                        val by = sy + (cy - sy) * e2
                        var dx = cx - sx; var dy = cy - sy
                        val dl = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                        dx /= dl; dy /= dl
                        // side view fading out as the front view fades in
                        drawPhoenix(c, perim * startFrac + perim, t, 1f - g, floatArrayOf(bx, by, dx, dy), 1f, (1f - g) * 0.6f, spark = false)
                        drawPhoenixFront(c, bx, by, base * (0.55f + 0.45f * g), t, g)
                    } else {
                        val g = (x - turn) / (1f - turn)
                        // rushing toward you: grows fast, with motion streaks behind it
                        val grow = Math.pow(7.0, (g * g).toDouble()).toFloat()
                        val alpha = if (g < 0.6f) 1f else (1f - (g - 0.6f) / 0.4f).coerceIn(0f, 1f)
                        for (ghost in 3 downTo 1) {
                            val gs = grow / (1f + ghost * 0.22f)
                            drawPhoenixFront(c, cx, cy, base * gs, t, alpha * 0.18f)
                        }
                        drawPhoenixFront(c, cx, cy, base * grow, t, alpha)
                        if (!burst && g > 0.55f) {
                            burst = true
                            repeat(90) {
                                val ang = rnd.nextFloat() * 6.2832f
                                val sp = (80f + rnd.nextFloat() * 260f) * d
                                embers.add(Ember(cx, cy, kotlin.math.cos(ang) * sp, kotlin.math.sin(ang) * sp,
                                    0.5f + rnd.nextFloat() * 0.7f, (1.6f + rnd.nextFloat() * 3f) * d))
                            }
                        }
                        if (g > 0.5f) {
                            val fx = (g - 0.5f) / 0.5f
                            val r = (maxOf(width, height) * (0.3f + 0.9f * fx)).coerceAtLeast(1f)
                            headPaint.shader = android.graphics.RadialGradient(
                                cx, cy, r,
                                intArrayOf(flameColor(0f, 0.9f * (1f - fx)), flameColor(0.3f, 0.45f * (1f - fx)), flameColor(0.6f, 0f)),
                                floatArrayOf(0f, 0.4f, 1f), android.graphics.Shader.TileMode.CLAMP
                            )
                            c.drawCircle(cx, cy, r, headPaint)
                        }
                    }
                }
            }
        }
        drawEmbers(c, dt)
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
            .setContentTitle(title.ifBlank { "YouTube Looper" })
            .setContentText(if (loopOn) "Looping A to B" else "YouTube Looper")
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
        intent?.action?.let { a -> if (a in setOf("rew", "ff", "toggle", "loop")) MediaHub.onAction?.invoke(a) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        MediaHub.serviceUp = false
        MediaHub.holdWake(this, false)
        super.onDestroy()
    }
}
