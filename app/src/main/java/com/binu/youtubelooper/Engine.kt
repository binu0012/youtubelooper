package com.binu.youtubelooper

import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.audio.AudioAttributes
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The app's player, living outside any screen so it keeps going with the phone locked and can
 * be driven by both the phone screen and Android Auto. It owns the ad-free player, the loop
 * (A to B, or the whole song), the media session (notification, lock screen, car) and playing
 * songs picked in the car. The phone screen reads and writes this same state.
 */
object Engine {
    lateinit var app: Context
        private set

    // ---- shared playback state ----
    var videoId: String? = null
    var title = ""
    var a: Float? = null
    var b: Float? = null
    var loopOn = false
    var songLoop = false
    var playing = false
    var dur = 0f
    var direct = false
    var chapters: List<Chapter> = emptyList()
    var carConnected = false

    /** Phone screen hooks (null when the screen isn't open). */
    var onChanged: (() -> Unit)? = null
    var onSongChanged: (() -> Unit)? = null
    var positionProvider: (() -> Float)? = null

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var exo: ExoPlayer? = null
    private var loadToken = 0
    private var jumpAt = 0L
    private var ticking = false

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        try { NewPipe.init(OkDownloader()) } catch (e: Exception) { }
    }

    // ---------- the ad-free player ----------

    fun player(ctx: Context): ExoPlayer {
        init(ctx)
        exo?.let { return it }
        // keep the last few minutes after they play so jumping back to A never restarts the file
        val lc = com.google.android.exoplayer2.DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 120_000, 1_500, 3_000)
            .setBackBuffer(240_000, true)
            .build()
        val p = ExoPlayer.Builder(app)
            .setLoadControl(lc)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true
            )
            .build()
        p.setSeekParameters(com.google.android.exoplayer2.SeekParameters.EXACT)
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = stateChanged(p)
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = stateChanged(p)
            override fun onPlaybackStateChanged(state: Int) {
                if (!direct) return
                if (state == Player.STATE_READY && p.duration != C.TIME_UNSET) dur = p.duration / 1000f
                if (state == Player.STATE_ENDED) {
                    val aa = a
                    when {
                        loopOn && aa != null -> { p.seekTo((aa * 1000).toLong()); p.play() }
                        songLoop -> { p.seekTo(0); p.play() }
                        else -> playing = false
                    }
                }
                publish()
            }
            override fun onPlayerError(error: PlaybackException) {
                // with the phone screen open it switches to YouTube's player itself;
                // without it (e.g. in the car) just say it can't play
                if (direct && onChanged == null) publishError("This song can't play right now")
            }
        })
        exo = p
        return p
    }

    private fun stateChanged(p: ExoPlayer) {
        if (!direct) return
        playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED
        startTicking()
        publish()
        onChanged?.invoke()
    }

    private fun pos(): Float = if (direct) (exo?.currentPosition ?: 0L) / 1000f else positionProvider?.invoke() ?: 0f

    // ---------- the loop: checked here so it works with no screen open ----------

    private val ticker = object : Runnable {
        override fun run() {
            val p = exo
            if (p == null || !direct || !playing) { ticking = false; exo?.volume = 1f; return }
            val aa = a
            val bb = b
            val t = p.currentPosition / 1000f
            if (loopOn && aa != null && bb != null && bb > aa && t >= bb) {
                p.seekTo((aa * 1000).toLong())
                jumpAt = SystemClock.elapsedRealtime()
                publish(aa)
            }
            smooth(p, aa, bb, t)
            ui.postDelayed(this, 20)
        }
    }

    private fun startTicking() {
        if (!ticking && direct && playing) { ticking = true; ui.post(ticker) }
    }

    /** Quick fade out just before B and back in after jumping to A, so the loop doesn't click. */
    private fun smooth(p: ExoPlayer, aa: Float?, bb: Float?, t: Float) {
        val fadeOut = 0.08f
        val fadeIn = 0.12f
        val since = (SystemClock.elapsedRealtime() - jumpAt) / 1000f
        var v = if (since < fadeIn) since / fadeIn else 1f
        if (loopOn && aa != null && bb != null && bb - aa > 0.6f) {
            val rem = bb - t
            if (rem in 0f..fadeOut) v = minOf(v, rem / fadeOut)
        }
        v = v.coerceIn(0f, 1f)
        if (abs(p.volume - v) > 0.01f) p.volume = v
    }

    // ---------- media session: notification, lock screen, headphones, Android Auto ----------

    fun session(ctx: Context): MediaSession {
        init(ctx)
        MediaHub.session?.let { return it }
        val ms = MediaSession(app, "LoopTube")
        ms.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = act("play")
            override fun onPause() = act("pause")
            override fun onSeekTo(pos: Long) {
                val h = MediaHub.onSeek
                if (h != null) h(pos / 1000f) else if (direct) { exo?.seekTo(pos); publish(pos / 1000f) }
            }
            override fun onSkipToNext() = act("ff")
            override fun onSkipToPrevious() = act("rew")
            override fun onCustomAction(action: String, extras: Bundle?) = act(action)
            override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) { playFromMediaId(mediaId ?: return) }
            override fun onPlayFromSearch(query: String?, extras: Bundle?) = playFromSearch(query ?: "")
        })
        MediaHub.session = ms
        return ms
    }

    /** A button from the notification, lock screen or car. The phone screen handles it when open. */
    fun act(action: String) {
        val h = MediaHub.onAction
        if (h != null) { h(action); return }
        val p = exo ?: return
        if (!direct) return
        when (action) {
            "play" -> p.play()
            "pause" -> p.pause()
            "toggle" -> p.playWhenReady = !p.playWhenReady
            "rew" -> p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0))
            "ff" -> p.seekTo(p.currentPosition + 10_000)
            "loop" -> {
                val aa = a
                val bb = b
                when {
                    songLoop -> songLoop = false
                    aa != null && bb != null -> {
                        loopOn = !loopOn
                        val t = p.currentPosition / 1000f
                        if (loopOn && (t < aa - 0.05f || t > bb)) p.seekTo((aa * 1000).toLong())
                    }
                    else -> songLoop = true      // nothing marked: repeat the whole song
                }
                startTicking()
            }
        }
        publish()
        onChanged?.invoke()
    }

    /** Push the current state to the notification, lock screen and car. */
    fun publish(at: Float? = null) {
        val ms = MediaHub.session ?: return
        if (videoId == null) return
        MediaHub.title = title
        MediaHub.playing = playing
        MediaHub.loopOn = loopOn
        ms.isActive = true
        val loopIcon = when {
            songLoop -> R.drawable.ic_repeat_one
            loopOn -> R.drawable.ic_loop_ab
            else -> R.drawable.ic_loop_off
        }
        val loopName = when { songLoop -> "Whole song loop"; loopOn -> "Loop A to B"; else -> "Loop off" }
        val st = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or
                    PlaybackState.ACTION_PLAY_FROM_SEARCH or PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS
            )
            .setState(
                if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                ((at ?: pos()) * 1000).toLong(),
                if (playing) 1f else 0f
            )
            .addCustomAction(PlaybackState.CustomAction.Builder("rew", "Back 10s", R.drawable.ic_rew10).build())
            .addCustomAction(PlaybackState.CustomAction.Builder("ff", "Forward 10s", R.drawable.ic_ff10).build())
            .addCustomAction(PlaybackState.CustomAction.Builder("loop", loopName, loopIcon).build())
            .build()
        ms.setPlaybackState(st)
        val aa = a
        val bb = b
        val md = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title.ifBlank { "LoopTube" })
            .putString(
                MediaMetadata.METADATA_KEY_ARTIST,
                when {
                    loopOn && aa != null && bb != null -> "Looping ${MainActivity.fmt(aa, false)} – ${MainActivity.fmt(bb, false)}"
                    songLoop -> "Looping the whole song"
                    else -> "LoopTube"
                }
            )
        if (dur > 0f) md.putLong(MediaMetadata.METADATA_KEY_DURATION, (dur * 1000).toLong())
        MediaHub.art?.let { md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        ms.setMetadata(md.build())
        MediaHub.holdWake(app, playing)
        MediaHub.repost(app)
    }

    private fun publishError(msg: String) {
        val ms = MediaHub.session ?: return
        ms.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or PlaybackState.ACTION_PLAY_FROM_SEARCH)
                .setState(PlaybackState.STATE_ERROR, 0, 0f)
                .setErrorMessage(msg)
                .build()
        )
    }

    // ---------- playing songs picked in the car (or anywhere without the phone screen) ----------

    /** The phone screen started its own song: forget any song the car was still loading. */
    fun cancelPending() { loadToken++ }

    /** "song:<id>" plays the whole song; "loop:<id>:<aMs>:<bMs>" plays a saved loop. */
    fun playFromMediaId(mediaId: String) {
        val store = LoopStore(app)
        val parts = mediaId.split(":")
        val id = parts.getOrNull(1) ?: return
        val name = store.favorites().firstOrNull { it.id == id }?.title
            ?: store.recent().firstOrNull { it.id == id }?.title ?: ""
        when (parts[0]) {
            "song" -> load(id, name, null, null)
            "loop" -> {
                val aa = parts.getOrNull(2)?.toFloatOrNull()?.div(1000f)
                val bb = parts.getOrNull(3)?.toFloatOrNull()?.div(1000f)
                load(id, name, aa, bb)
            }
        }
    }

    /** "Hey Google, play … on LoopTube": plays the top song match. */
    fun playFromSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            // empty request ("play LoopTube"): pick up the most recent song
            LoopStore(app).recent().firstOrNull()?.let { load(it.id, it.title, null, null) }
            return
        }
        io.execute {
            try {
                val ex = ServiceList.YouTube.getSearchExtractor(q, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
                ex.fetchPage()
                val item = ex.initialPage.items.filterIsInstance<StreamInfoItem>().firstOrNull()
                val id = item?.url?.let { MainActivity.extractId(it) }
                if (id == null) ui.post { publishError("No song found for \"$q\"") }
                else ui.post { load(id, item.name ?: q, null, null) }
            } catch (e: Throwable) {
                ui.post { publishError("Search isn't working right now") }
            }
        }
    }

    fun load(id: String, name: String, a0: Float?, b0: Float?) {
        val p = player(app)
        val token = ++loadToken
        videoId = id
        title = name
        a = a0
        b = b0
        loopOn = a0 != null && b0 != null
        if (loopOn) songLoop = false
        dur = 0f
        chapters = emptyList()
        direct = true
        playing = false
        p.stop()
        remember(id, name)
        MediaHub.art = null
        loadArt(id)
        publish(a0 ?: 0f)
        onSongChanged?.invoke()
        val at = ((a0 ?: 0f) * 1000).toLong()
        val off = Offline(app).get(id)
        if (off != null) {
            chapters = off.chapters
            if (title.isBlank()) title = off.title
            p.setMediaSource(
                com.google.android.exoplayer2.source.ProgressiveMediaSource.Factory(
                    com.google.android.exoplayer2.upstream.DefaultDataSource.Factory(app)
                ).createMediaSource(MediaItem.fromUri(Uri.fromFile(off.file)))
            )
            p.prepare(); p.seekTo(at); p.playWhenReady = true
            keepAlive()
            return
        }
        io.execute {
            try {
                val r = DirectAudio.resolve(id)
                ui.post {
                    if (token != loadToken) return@post
                    chapters = r.chapters
                    if (title.isBlank()) title = r.title
                    p.setMediaSource(DirectAudio.mediaSource(r))
                    p.prepare(); p.seekTo(at); p.playWhenReady = true
                    keepAlive()
                    publish(); onChanged?.invoke()
                }
            } catch (e: Throwable) {
                ui.post { if (token == loadToken) publishError("This song can't play in the car") }
            }
        }
    }

    /** Add to Recently played and play counts (same storage the phone screen uses). */
    private fun remember(id: String, name: String) {
        val store = LoopStore(app)
        val recent = store.recent()
        recent.removeAll { it.id == id }
        recent.add(0, Favorite(id, name))
        while (recent.size > 15) recent.removeAt(recent.size - 1)
        store.saveRecent(recent)
        val stats = store.stats()
        val s = stats.getOrPut(id) { longArrayOf(0, 0) }
        s[0]++
        s[1] = System.currentTimeMillis()
        store.saveStats(stats)
    }

    private fun loadArt(id: String) {
        io.execute {
            try {
                val off = Offline(app).get(id)
                val bmp = off?.thumb?.let { android.graphics.BitmapFactory.decodeFile(it.path) } ?: run {
                    val req = okhttp3.Request.Builder().url("https://i.ytimg.com/vi/$id/hqdefault.jpg").build()
                    http.newCall(req).execute().use { r -> r.body?.byteStream()?.let { android.graphics.BitmapFactory.decodeStream(it) } }
                }
                if (bmp != null) ui.post { if (videoId == id) { MediaHub.art = bmp; publish() } }
            } catch (e: Exception) { }
        }
    }

    /** Keep playing with the screen off: the notification service (best effort from the background). */
    private fun keepAlive() {
        try {
            app.startForegroundService(Intent(app, PlaybackService::class.java).putExtra("title", title))
        } catch (e: Exception) { }
    }
}
