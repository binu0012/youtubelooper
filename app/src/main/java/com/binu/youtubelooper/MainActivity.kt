package com.binu.youtubelooper

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.audio.AudioAttributes
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : ComponentActivity() {

    private data class Result(val id: String, val title: String, val sub: String, val thumb: String?)

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(4)
    private lateinit var store: LoopStore
    private var saved = mutableListOf<SavedLoop>()
    private var favs = mutableListOf<Favorite>()

    // player state
    private lateinit var playerView: YouTubePlayerView
    private lateinit var exo: ExoPlayer
    private var direct = false      // true = ad-free audio player, false = YouTube's player
    private var loadToken = 0
    private var player: YouTubePlayer? = null
    private var pending: (() -> Unit)? = null
    private var videoId: String? = null
    private var title = ""
    private var a: Float? = null
    private var b: Float? = null
    private var loopOn = false
    private var playing = false
    private var cur = 0f
    private var curAt = 0L
    private var dur = 0f
    private var lastSeekAt = 0L
    private var serviceOn = false
    private var musicMode = true
    private var searchToken = 0
    private var suggestToken = 0
    private var history = mutableListOf<String>()
    private var ignoreText = false

    // views
    private lateinit var query: EditText
    private lateinit var modeBtn: Button
    private lateinit var results: LinearLayout
    private lateinit var suggest: LinearLayout
    private lateinit var empty: TextView
    private lateinit var art: ImageView
    private lateinit var nowText: TextView
    private lateinit var bar: LoopBar
    private lateinit var curText: TextView
    private lateinit var abText: TextView
    private lateinit var durText: TextView
    private lateinit var playBtn: Button
    private lateinit var loopBtn: Button
    private lateinit var setABtn: Button
    private lateinit var setBBtn: Button
    private lateinit var savedList: LinearLayout
    private lateinit var favList: LinearLayout
    private lateinit var heartBtn: Button
    private lateinit var lockOverlay: FrameLayout
    private lateinit var scroll: ScrollView

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.statusBarColor = Colors.BG
        @Suppress("DEPRECATION")
        window.navigationBarColor = Colors.BG

        store = LoopStore(this)
        saved = store.all()
        favs = store.favorites()
        history = store.history()
        try { NewPipe.init(OkDownloader()) } catch (e: Exception) { }

        setContentView(buildUi())
        setupPlayer()
        renderSaved()
        renderFavs()
        refresh()
        ui.post(ticker)
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        stopService(Intent(this, PlaybackService::class.java))
        exo.release()
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------- UI ----------

    private fun bgShape(color: Int, radius: Int = 18) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius.dp.toFloat()
    }

    private fun key(text: String, color: Int = Colors.KEY, height: Int = 64, size: Float = 18f, click: () -> Unit) =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            stateListAnimator = null
            setTextColor(Colors.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            typeface = Typeface.DEFAULT_BOLD
            background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), bgShape(color), null)
            minHeight = height.dp
            minimumHeight = height.dp
            setPadding(8.dp, 0, 8.dp, 0)
            setOnClickListener { click() }
            tag = height
        }

    private fun Button.recolor(color: Int, textColor: Int = Colors.INK) {
        background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), bgShape(color), null)
        setTextColor(textColor)
    }

    private fun label(text: String = "", size: Float = 16f, color: Int = Colors.INK, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun row(gap: Int, vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, v ->
            val h = (v.tag as? Int)?.dp ?: ViewGroup.LayoutParams.WRAP_CONTENT
            addView(v, LinearLayout.LayoutParams(0, h, 1f).apply { if (i > 0) marginStart = gap.dp })
        }
    }

    private fun LinearLayout.add(v: View, top: Int = 0, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) {
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply { topMargin = top.dp })
    }

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Colors.BG) }
        scroll = ScrollView(this).apply { isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 12.dp, 12.dp, 32.dp)
        }
        scroll.addView(col)
        root.addView(scroll)

        // search bar
        query = EditText(this).apply {
            hint = "Search songs or paste a link"
            setHintTextColor(Colors.DIM)
            setTextColor(Colors.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = bgShape(Colors.PANEL)
            setPadding(16.dp, 0, 16.dp, 0)
            tag = 64
            setOnEditorActionListener { _, action, ev ->
                if (action == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    doSearch(); true
                } else false
            }
        }
        val go = key("🔍", height = 64, size = 22f) { doSearch() }
        modeBtn = key("Songs", height = 64, size = 16f) {
            musicMode = !musicMode
            modeBtn.text = if (musicMode) "Songs" else "Videos"
            if (query.text.isNotBlank()) doSearch()
        }
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(query, LinearLayout.LayoutParams(0, 64.dp, 1f))
            addView(go, LinearLayout.LayoutParams(64.dp, 64.dp).apply { marginStart = 8.dp })
            addView(modeBtn, LinearLayout.LayoutParams(88.dp, 64.dp).apply { marginStart = 8.dp })
        }
        col.add(searchRow)

        suggest = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bgShape(Colors.PANEL)
            setPadding(6.dp, 6.dp, 6.dp, 6.dp)
            visibility = View.GONE
        }
        col.add(suggest, top = 6)
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                if (!ignoreText && query.hasFocus()) updateSuggestions()
            }
        })
        query.setOnFocusChangeListener { _, focused ->
            if (focused) updateSuggestions() else suggest.visibility = View.GONE
        }

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        col.add(results, top = 10)

        // player
        val playerBox = FrameLayout(this).apply { background = bgShape(0xFF000000.toInt(), 20); clipToOutline = true }
        playerView = YouTubePlayerView(this)
        playerBox.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        art = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFF000000.toInt())
            visibility = View.GONE
        }
        playerBox.addView(art, FrameLayout.LayoutParams(-1, -1))
        empty = label("Search for a song to start", 17f, Colors.DIM).apply { gravity = Gravity.CENTER }
        playerBox.addView(empty, FrameLayout.LayoutParams(-1, -1))
        val w = resources.displayMetrics.widthPixels - 24.dp
        col.add(playerBox, top = 12, height = (w * 9 / 16).coerceAtMost(420.dp))

        nowText = label("", 17f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        heartBtn = key("♡", Colors.PANEL, 64, 26f) { toggleFav() }
        col.add(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(nowText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(heartBtn, LinearLayout.LayoutParams(72.dp, 64.dp).apply { marginStart = 8.dp })
        }, top = 8)

        bar = LoopBar(this).apply { onSeek = { seek(it) } }
        col.add(bar, top = 10, height = 56.dp)

        curText = label("0:00.0", 18f)
        abText = label("", 18f, Colors.MARK, bold = true).apply { gravity = Gravity.CENTER }
        durText = label("0:00", 18f).apply { gravity = Gravity.END }
        val times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(curText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(abText, LinearLayout.LayoutParams(0, -2, 2f))
            addView(durText, LinearLayout.LayoutParams(0, -2, 1f))
        }
        col.add(times, top = 4)

        // big keys
        playBtn = key("▶ Play", height = 96, size = 26f) { togglePlay() }
        loopBtn = key("Loop off", height = 96, size = 24f) { toggleLoop() }
        col.add(row(12, playBtn, loopBtn), top = 14)
        setABtn = key("Set A", Colors.MARK_DARK, 84, 24f) { setA() }
        setBBtn = key("Set B", Colors.MARK_DARK, 84, 24f) { setB() }
        col.add(row(12, setABtn, setBBtn), top = 12)
        col.add(row(8,
            key("A −½s", height = 60, size = 16f) { nudge(true, -0.5f) },
            key("A +½s", height = 60, size = 16f) { nudge(true, 0.5f) },
            key("B −½s", height = 60, size = 16f) { nudge(false, -0.5f) },
            key("B +½s", height = 60, size = 16f) { nudge(false, 0.5f) }), top = 10)
        col.add(row(10,
            key("⏮ To A", height = 64) { seek(a ?: 0f) },
            key("★ Save", height = 64) { saveLoop() },
            key("🔒 Lock", height = 64) { lockOverlay.visibility = View.VISIBLE; hideKeyboard() }), top = 12)

        col.add(label("Favorites", 20f, bold = true), top = 26)
        favList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.add(favList, top = 8)

        col.add(label("Saved loops", 20f, bold = true), top = 26)
        savedList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.add(savedList, top = 8)

        // splash lock
        lockOverlay = FrameLayout(this).apply {
            setBackgroundColor(0x99031419.toInt())
            isClickable = true
            visibility = View.GONE
        }
        val unlock = key("Locked · hold to unlock", Colors.PANEL, 110, 22f) { toast("Hold the button to unlock") }
        unlock.setOnLongClickListener { lockOverlay.visibility = View.GONE; true }
        lockOverlay.addView(unlock, FrameLayout.LayoutParams(-1, 110.dp, Gravity.BOTTOM).apply {
            setMargins(24.dp, 0, 24.dp, 48.dp)
        })
        root.addView(lockOverlay, FrameLayout.LayoutParams(-1, -1))
        return root
    }

    // ---------- player ----------

    private fun setupPlayer() {
        exo = ExoPlayer.Builder(this)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true
            )
            .build()
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!direct) return
                playing = exo.playWhenReady && exo.playbackState != Player.STATE_ENDED
                updateService(); refresh()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!direct) return
                playing = playWhenReady && exo.playbackState != Player.STATE_ENDED
                updateService(); refresh()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (!direct) return
                if (state == Player.STATE_READY && exo.duration != C.TIME_UNSET) dur = exo.duration / 1000f
                if (state == Player.STATE_ENDED) {
                    val aa = a
                    if (loopOn && aa != null) { seek(aa); exo.play() } else { playing = false; updateService() }
                }
                refresh()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!direct) return
                // Ad-free audio got blocked: switch to YouTube's player at the same spot.
                val id = videoId ?: return
                val at = now()
                toast("Switching to YouTube's player for this song")
                startEmbed(id, at)
            }
        })

        lifecycle.addObserver(playerView)
        playerView.enableBackgroundPlayback(true)
        playerView.addYouTubePlayerListener(object : AbstractYouTubePlayerListener() {
            override fun onReady(youTubePlayer: YouTubePlayer) {
                player = youTubePlayer
                pending?.invoke()
                pending = null
            }

            override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerConstants.PlayerState) {
                if (direct) return
                playing = state == PlayerConstants.PlayerState.PLAYING
                if (playing) curAt = SystemClock.elapsedRealtime()
                if (state == PlayerConstants.PlayerState.ENDED && loopOn && a != null) {
                    youTubePlayer.seekTo(a!!); youTubePlayer.play()
                }
                updateService()
                refresh()
            }

            override fun onCurrentSecond(youTubePlayer: YouTubePlayer, second: Float) {
                if (direct) return
                // ignore stale updates right after we jump back to A
                if (SystemClock.elapsedRealtime() - lastSeekAt < 350) return
                cur = second
                curAt = SystemClock.elapsedRealtime()
            }

            override fun onVideoDuration(youTubePlayer: YouTubePlayer, duration: Float) {
                if (direct) return
                dur = duration
                refresh()
            }

            override fun onError(youTubePlayer: YouTubePlayer, error: PlayerConstants.PlayerError) {
                if (direct) return
                toast(
                    if (error == PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER)
                        "This upload can't play in other apps. Try another version of the song (Videos mode, a lyric video, etc)."
                    else "Can't play this one ($error)"
                )
            }
        })
    }

    /** Best guess at the current time, even between player updates. */
    private fun now(): Float = when {
        direct -> exo.currentPosition / 1000f
        playing -> cur + (SystemClock.elapsedRealtime() - curAt) / 1000f
        else -> cur
    }

    private val ticker = object : Runnable {
        override fun run() {
            val aa = a
            val bb = b
            if (direct && dur <= 0f && exo.duration != C.TIME_UNSET && exo.duration > 0) { dur = exo.duration / 1000f; refresh() }
            if (loopOn && playing && aa != null && bb != null && bb > aa && now() >= bb) seek(aa)
            curText.text = fmt(now(), true)
            bar.position = now()
            bar.invalidate()
            ui.postDelayed(this, if (direct) 20L else 40L)
        }
    }

    private fun seek(t: Float) {
        if (videoId == null) return
        if (direct) {
            exo.seekTo((t * 1000).toLong())
            return
        }
        val p = player ?: return
        p.seekTo(t)
        cur = t
        curAt = SystemClock.elapsedRealtime()
        lastSeekAt = curAt
    }

    private fun load(id: String, t: String, a0: Float? = null, b0: Float? = null) {
        val token = ++loadToken
        videoId = id
        title = t
        a = a0
        b = b0
        loopOn = a0 != null && b0 != null
        dur = 0f
        cur = a0 ?: 0f
        playing = false
        exo.stop()
        player?.pause()
        art.setImageDrawable(null)
        art.visibility = View.GONE
        empty.text = "Loading…"
        empty.visibility = View.VISIBLE
        results.visibility = View.GONE
        refresh()
        scroll.smoothScrollTo(0, 0)
        io.execute {
            try {
                val r = DirectAudio.resolve(id)
                ui.post { if (token == loadToken) startDirect(r, a0 ?: 0f) }
            } catch (e: Throwable) {
                ui.post { if (token == loadToken) startEmbed(id, a0 ?: 0f) }
            }
        }
    }

    /** Ad-free: play the raw audio ourselves. */
    private fun startDirect(r: Resolved, at: Float) {
        direct = true
        if (title.isBlank()) title = r.title
        exo.setMediaSource(DirectAudio.mediaSource(r))
        exo.prepare()
        exo.seekTo((at * 1000).toLong())
        exo.playWhenReady = true
        playerView.visibility = View.INVISIBLE
        empty.visibility = View.GONE
        art.visibility = View.VISIBLE
        r.thumb?.let { loadThumb(it, art) }
        refresh()
    }

    /** Fallback: YouTube's own player (may show ads). */
    private fun startEmbed(id: String, at: Float) {
        direct = false
        exo.stop()
        art.visibility = View.GONE
        playerView.visibility = View.VISIBLE
        val p = player
        if (p == null) {
            pending = { startEmbed(id, at) }
            return
        }
        cur = at
        curAt = SystemClock.elapsedRealtime()
        lastSeekAt = curAt
        p.loadVideo(id, at)
        empty.visibility = View.GONE
        if (title.isBlank()) fetchTitle(id)
        refresh()
    }

    private fun updateService() {
        val want = playing && videoId != null
        if (want == serviceOn) return
        val i = Intent(this, PlaybackService::class.java).putExtra("title", title)
        try {
            if (want) startForegroundService(i) else stopService(i)
            serviceOn = want
        } catch (e: Exception) {
            // Android can refuse to start it from the background; playback still works with the screen on.
        }
    }

    // ---------- controls ----------

    private fun ready(): Boolean {
        if (videoId == null || (!direct && player == null)) { toast("Pick a song first"); return false }
        return true
    }

    private fun togglePlay() {
        if (!ready()) return
        if (direct) {
            if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(((a ?: 0f) * 1000).toLong())
            exo.playWhenReady = !exo.playWhenReady
        } else if (playing) player?.pause() else player?.play()
    }

    private fun toggleLoop() {
        if (a == null || b == null) { toast("Set A and B first"); return }
        loopOn = !loopOn
        refresh()
    }

    private fun setA() {
        if (!ready()) return
        a = now()
        if (b != null && b!! <= a!!) b = null
        refresh()
    }

    private fun setB() {
        if (!ready()) return
        val t = now()
        val aa = a
        if (aa == null || t <= aa) { toast("Set A first, then B after it"); return }
        b = t
        loopOn = true
        seek(aa)
        refresh()
    }

    private fun nudge(isA: Boolean, d: Float) {
        if (!ready()) return
        if (isA) {
            val aa = a ?: run { toast("Set A first"); return }
            var n = (aa + d).coerceAtLeast(0f)
            b?.let { if (n >= it) n = it - 0.5f }
            a = n
            seek(n)
        } else {
            val bb = b ?: run { toast("Set B first"); return }
            val n = (bb + d).coerceAtLeast((a ?: 0f) + 0.5f)
            b = n
            seek(maxOf(a ?: 0f, n - 2f))
        }
        refresh()
    }

    private fun saveLoop() {
        val id = videoId
        val aa = a
        val bb = b
        if (id == null || aa == null || bb == null) { toast("Set A and B first"); return }
        saved.add(0, SavedLoop(id, title, aa, bb))
        store.save(saved)
        renderSaved()
        toast("Loop saved")
    }

    private fun refresh() {
        playBtn.text = if (playing) "⏸ Pause" else "▶ Play"
        loopBtn.text = if (loopOn) "🔁 Loop on" else "Loop off"
        if (loopOn) loopBtn.recolor(Colors.ACC, Colors.ACC_INK) else loopBtn.recolor(Colors.KEY)
        setABtn.text = a?.let { "A " + fmt(it, true) } ?: "Set A"
        setBBtn.text = b?.let { "B " + fmt(it, true) } ?: "Set B"
        if (a != null) setABtn.recolor(Colors.MARK, Colors.MARK_INK) else setABtn.recolor(Colors.MARK_DARK)
        if (b != null) setBBtn.recolor(Colors.MARK, Colors.MARK_INK) else setBBtn.recolor(Colors.MARK_DARK)
        abText.text = if (a == null && b == null) "" else "A ${a?.let { fmt(it, true) } ?: "–"}  B ${b?.let { fmt(it, true) } ?: "–"}"
        durText.text = if (dur > 0) fmt(dur, false) else ""
        nowText.text = title
        val isFav = videoId != null && favs.any { it.id == videoId }
        heartBtn.text = if (isFav) "♥" else "♡"
        heartBtn.setTextColor(if (isFav) Colors.MARK else Colors.INK)
        bar.duration = dur
        bar.a = a
        bar.b = b
        bar.invalidate()
    }

    private fun toggleFav() {
        val id = videoId ?: run { toast("Pick a song first"); return }
        val existing = favs.indexOfFirst { it.id == id }
        if (existing >= 0) {
            favs.removeAt(existing)
            toast("Removed from favorites")
        } else {
            favs.add(0, Favorite(id, title))
            toast("Added to favorites")
        }
        store.saveFavorites(favs)
        renderFavs()
        refresh()
    }

    private fun renderFavs() {
        favList.removeAllViews()
        if (favs.isEmpty()) {
            favList.addView(label("Tap ♡ next to a song's name to add it here.", 16f, Colors.DIM))
            return
        }
        favs.forEachIndexed { i, f ->
            val open = key("", Colors.KEY, 64, 17f) { load(f.id, f.title) }.apply {
                text = "♥  " + f.title.ifBlank { f.id }
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(16.dp, 8.dp, 16.dp, 8.dp)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val del = key("✕", Colors.DANGER, 64, 22f) {
                favs.removeAt(i)
                store.saveFavorites(favs)
                renderFavs()
                refresh()
                toast("Removed from favorites")
            }
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(open, LinearLayout.LayoutParams(0, -2, 1f))
                addView(del, LinearLayout.LayoutParams(72.dp, 64.dp).apply { marginStart = 8.dp })
            }
            favList.add(r, top = if (i == 0) 0 else 10)
        }
    }

    private fun renderSaved() {
        savedList.removeAllViews()
        if (saved.isEmpty()) {
            savedList.addView(label("Set A and B, then tap Save.", 16f, Colors.DIM))
            return
        }
        saved.forEachIndexed { i, s ->
            val open = key("", Colors.KEY, 72, 16f) { load(s.id, s.title, s.a, s.b) }.apply {
                text = "${s.title.ifBlank { s.id }}\n${fmt(s.a, true)} to ${fmt(s.b, true)}"
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(16.dp, 8.dp, 16.dp, 8.dp)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val del = key("✕", Colors.DANGER, 72, 22f) {
                saved.removeAt(i)
                store.save(saved)
                renderSaved()
                toast("Loop deleted")
            }
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(open, LinearLayout.LayoutParams(0, -2, 1f))
                addView(del, LinearLayout.LayoutParams(72.dp, 72.dp).apply { marginStart = 8.dp })
            }
            savedList.add(r, top = if (i == 0) 0 else 10)
        }
    }

    // ---------- search ----------

    // ---------- suggestions & history ----------

    private val fetchSuggestions = Runnable {
        val q = query.text.toString().trim()
        if (q.isEmpty() || extractId(q) != null) return@Runnable
        val token = suggestToken
        io.execute {
            val list = try {
                ServiceList.YouTube.suggestionExtractor.suggestionList(q)
            } catch (e: Throwable) {
                emptyList<String>()
            }
            ui.post {
                if (token == suggestToken && query.hasFocus() && query.text.toString().trim() == q) {
                    renderSuggestions(q, list)
                }
            }
        }
    }

    private fun updateSuggestions() {
        suggestToken++
        ui.removeCallbacks(fetchSuggestions)
        val q = query.text.toString().trim()
        renderSuggestions(q, emptyList())
        if (q.isNotEmpty() && extractId(q) == null) ui.postDelayed(fetchSuggestions, 250)
    }

    private fun renderSuggestions(q: String, live: List<String>) {
        suggest.removeAllViews()
        val past = if (q.isEmpty()) history.take(8)
        else history.filter { it.contains(q, ignoreCase = true) && !it.equals(q, ignoreCase = true) }.take(3)
        val fresh = live.filter { s -> past.none { it.equals(s, ignoreCase = true) } }.take(6)

        past.forEach { h ->
            val pick = suggestRow("🕘  $h") { pickSuggestion(h) }
            val del = key("✕", Colors.PANEL, 56, 18f) {
                history.remove(h)
                store.saveHistory(history)
                renderSuggestions(q, live)
            }
            suggest.add(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(pick, LinearLayout.LayoutParams(0, 56.dp, 1f))
                addView(del, LinearLayout.LayoutParams(56.dp, 56.dp))
            })
        }
        fresh.forEach { s -> suggest.add(suggestRow("🔍  $s") { pickSuggestion(s) }) }
        if (q.isEmpty() && history.isNotEmpty()) {
            suggest.add(suggestRow("Clear search history", Colors.DIM) {
                history.clear()
                store.saveHistory(history)
                renderSuggestions(q, live)
            })
        }
        suggest.visibility = if (suggest.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun suggestRow(text: String, color: Int = Colors.INK, click: () -> Unit) =
        key(text, Colors.PANEL, 56, 17f, click).apply {
            setTextColor(color)
            typeface = Typeface.DEFAULT
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(12.dp, 0, 12.dp, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun pickSuggestion(text: String) {
        ignoreText = true
        query.setText(text)
        query.setSelection(text.length)
        ignoreText = false
        doSearch()
    }

    private fun remember(q: String) {
        history.removeAll { it.equals(q, ignoreCase = true) }
        history.add(0, q)
        while (history.size > 30) history.removeAt(history.size - 1)
        store.saveHistory(history)
    }

    private fun doSearch() {
        val q = query.text.toString().trim()
        if (q.isEmpty()) return
        suggestToken++
        ui.removeCallbacks(fetchSuggestions)
        suggest.visibility = View.GONE
        hideKeyboard()
        extractId(q)?.let { load(it, ""); return }
        remember(q)
        val token = ++searchToken
        showMessage("Searching…")
        val filter = if (musicMode) YoutubeSearchQueryHandlerFactory.MUSIC_SONGS else YoutubeSearchQueryHandlerFactory.VIDEOS
        io.execute {
            try {
                val ex = ServiceList.YouTube.getSearchExtractor(q, listOf(filter), "")
                ex.fetchPage()
                val items = ex.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull { item ->
                    val id = extractId(item.url) ?: return@mapNotNull null
                    val secs = item.duration
                    val sub = listOfNotNull(
                        item.uploaderName?.ifBlank { null },
                        if (secs > 0) fmt(secs.toFloat(), false) else null
                    ).joinToString(" · ")
                    val thumb = item.thumbnails.minByOrNull { img -> abs(img.height - 200) }?.url
                    Result(id, item.name ?: "", sub, thumb)
                }
                ui.post { if (token == searchToken) showResults(items) }
            } catch (e: Throwable) {
                ui.post { if (token == searchToken) showMessage("Search failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun showMessage(text: String) {
        results.removeAllViews()
        results.addView(label(text, 16f, Colors.DIM).apply { setPadding(8.dp, 12.dp, 8.dp, 12.dp) })
        results.visibility = View.VISIBLE
    }

    private fun showResults(items: List<Result>) {
        if (items.isEmpty()) { showMessage("No results."); return }
        results.removeAllViews()
        items.forEachIndexed { i, r ->
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = bgShape(0xFF000000.toInt(), 10)
                clipToOutline = true
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(r.title, 17f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                addView(label(r.sub, 14f, Colors.DIM).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), bgShape(Colors.PANEL), null)
                setPadding(8.dp, 8.dp, 12.dp, 8.dp)
                minimumHeight = 84.dp
                isClickable = true
                setOnClickListener { load(r.id, r.title) }
                addView(img, LinearLayout.LayoutParams(68.dp, 68.dp))
                addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 12.dp })
            }
            results.add(item, top = if (i == 0) 0 else 8)
            r.thumb?.let { url -> loadThumb(url, img) }
        }
        results.add(key("Close results", Colors.PANEL, 56, 16f) { results.visibility = View.GONE }, top = 8)
        results.visibility = View.VISIBLE
    }

    private fun loadThumb(url: String, into: ImageView) {
        io.execute {
            try {
                val req = okhttp3.Request.Builder().url(url).build()
                val bmp = http.newCall(req).execute().use { resp ->
                    resp.body?.byteStream()?.let { BitmapFactory.decodeStream(it) }
                }
                if (bmp != null) ui.post { into.setImageBitmap(bmp) }
            } catch (e: Exception) { }
        }
    }

    private fun fetchTitle(id: String) {
        io.execute {
            try {
                val url = "https://www.youtube.com/oembed?format=json&url=https://www.youtube.com/watch?v=$id"
                val body = http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { it.body?.string() }
                val t = JSONObject(body ?: return@execute).optString("title")
                ui.post { if (videoId == id && title.isBlank()) { title = t; refresh() } }
            } catch (e: Exception) { }
        }
    }

    private fun handleShare(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val id = extractId(text)
        if (id == null) { toast("That share didn't include a YouTube link"); return }
        load(id, "")
        i.action = null
    }

    // ---------- helpers ----------

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(query.windowToken, 0)
        query.clearFocus()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    companion object {
        private val ID_RE = Regex("(?:youtu\\.be/|[?&]v=|/shorts/|/embed/|/live/)([\\w-]{11})")

        fun extractId(s: String): String? =
            ID_RE.find(s)?.groupValues?.get(1)

        fun fmt(t: Float, tenths: Boolean): String {
            if (t < 0f) return "–"
            val m = (t / 60).toInt()
            val s = t - m * 60
            return if (tenths) String.format(Locale.US, "%d:%04.1f", m, s)
            else String.format(Locale.US, "%d:%02d", m, s.toInt())
        }
    }
}
