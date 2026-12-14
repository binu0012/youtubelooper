package com.binu.youtubelooper

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.speech.RecognizerIntent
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
    private var chapters: List<Chapter> = emptyList()
    private var playing = false
    private var cur = 0f
    private var curAt = 0L
    private var dur = 0f
    private var lastSeekAt = 0L
    private var jumpAt = 0L
    private var lastStateSave = 0L
    private lateinit var offline: Offline
    private var downloadingId: String? = null
    private var dlPct = 0
    private var dlConfirmAt = 0L
    private lateinit var dlBtn: IconKey
    private lateinit var plBtn: IconKey
    private var playlists = mutableListOf<Playlist>()
    private var stats = mutableMapOf<String, LongArray>()
    private var favFilter = "all"
    private var favSort = "added"
    private var favQuery = ""
    private lateinit var favChips: LinearLayout
    private lateinit var sortBtn: Button
    private var serviceOn = false
    private var musicMode = true
    private var searchToken = 0
    private var suggestToken = 0
    private var history = mutableListOf<String>()
    private var ignoreText = false

    // views
    private lateinit var query: EditText
    private lateinit var modeBtn: Button
    private lateinit var modeVideos: Button

    private fun setSearchMode(music: Boolean, search: Boolean = true) {
        val changed = music != musicMode
        musicMode = music
        modeBtn.recolor(if (music) Colors.ACC else Colors.KEY, if (music) Colors.ACC_INK else Colors.INK)
        modeVideos.recolor(if (!music) Colors.ACC else Colors.KEY, if (!music) Colors.ACC_INK else Colors.INK)
        if (search && changed && query.text.isNotBlank()) doSearch()
    }
    private lateinit var results: LinearLayout
    private lateinit var suggest: LinearLayout
    private lateinit var empty: TextView
    private lateinit var art: ImageView
    private lateinit var nowText: TextView
    private lateinit var bar: LoopBar
    private lateinit var curText: TextView
    private lateinit var abText: TextView
    private lateinit var durText: TextView
    private lateinit var playBtn: IconKey
    private lateinit var loopBtn: IconKey
    private lateinit var setABtn: Button
    private lateinit var setBBtn: Button
    private lateinit var favList: LinearLayout
    private lateinit var heartBtn: IconKey
    private lateinit var coverZones: LinearLayout
    private lateinit var coverPlayIcon: ImageView
    private lateinit var loopGlow: LoopGlowView
    private val coverIcons = mutableListOf<ImageView>()
    private var coverIconsShown = true
    private val hideCoverIcons = Runnable {
        if (!playing) return@Runnable
        coverIconsShown = false
        coverIcons.forEach { it.animate().cancel(); it.animate().alpha(0f).setStartDelay(0).setDuration(600).start() }
    }

    /** Cover icons fade away 3 s after you last touched them while music plays; tap the cover to bring them back. */
    private fun showCoverIcons() {
        coverIconsShown = true
        coverIcons.forEach { it.animate().cancel(); it.animate().alpha(0.6f).setStartDelay(0).setDuration(250).start() }
        scheduleHideCoverIcons()
    }

    private fun scheduleHideCoverIcons() {
        ui.removeCallbacks(hideCoverIcons)
        if (playing) ui.postDelayed(hideCoverIcons, 3000)
    }
    private lateinit var toABig: IconKey
    private lateinit var saveBtn: IconKey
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

        Fonts.init(this)
        store = LoopStore(this)
        saved = store.all()
        favs = store.favorites()
        // songs with loops saved before loops lived under songs
        saved.asReversed().forEach { l -> if (favs.none { it.id == l.id }) favs.add(Favorite(l.id, l.title)) }
        store.saveFavorites(favs)
        history = store.history()
        recent = store.recent()
        playlists = store.playlists()
        stats = store.stats()
        favFilter = store.getString("favFilter", "all")
        favSort = store.getString("favSort", "added")
        try { NewPipe.init(OkDownloader()) } catch (e: Exception) { }

        setContentView(buildUi())
        arrange(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        showTab(0)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    lockOverlay.visibility == View.VISIBLE -> toast("Hold the button to unlock")
                    searchOverlay.visibility == View.VISIBLE -> closeSearch()
                    songsScroll.visibility == View.VISIBLE -> showTab(0)
                    chaptersOverlay.visibility == View.VISIBLE -> chaptersOverlay.visibility = View.GONE
                    // comment view: back flips the card to the control view
                    showingComments && !landscape -> flipPanel(true)
                    // picked a song from search and it wasn't the one: back to those results
                    cameFromSearch && results.childCount > 0 -> reopenResults()
                    else -> moveTaskToBack(true) // keep the music going
                }
            }
        })
        offline = Offline(this)
        setupPlayer()
        setupMedia()
        renderSaved()
        renderFavs()
        renderRecent()
        refresh()
        ui.post(ticker)
        checkForUpdate()
        askNotificationPermission()
        if (intent?.action == Intent.ACTION_SEND) handleShare(intent) else restoreState()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onStop() {
        super.onStop()
        saveState()
    }

    override fun onDestroy() {
        saveState()
        ui.removeCallbacksAndMessages(null)
        MediaHub.onAction = null
        MediaHub.session?.release()
        MediaHub.session = null
        MediaHub.holdWake(this, false)
        stopService(Intent(this, PlaybackService::class.java))
        exo.release()
        try { playerView.release() } catch (e: Exception) { }
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------- UI ----------

    private fun bgShape(color: Int, radius: Int = 18) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius.dp.toFloat()
    }

    private fun key(text: CharSequence, color: Int = Colors.KEY, height: Int = 64, size: Float = 18f, click: () -> Unit) =
        object : Button(this) {
            override fun setText(t: CharSequence?, type: BufferType?) = super.setText(mixDigits(t), BufferType.SPANNABLE)
        }.apply {
            this.text = text
            isAllCaps = false
            stateListAnimator = null
            setTextColor(Colors.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            typeface = Fonts.bold
            background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), bgShape(color), null)
            minHeight = height.dp
            minimumHeight = height.dp
            minWidth = 0
            minimumWidth = 0
            setPadding(8.dp, 0, 8.dp, 0)
            setOnClickListener { click() }
            tag = height
        }

    private fun Button.recolor(color: Int, textColor: Int = Colors.INK) {
        background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), bgShape(color), null)
        setTextColor(textColor)
    }

    private fun label(text: CharSequence = "", size: Float = 16f, color: Int = Colors.INK, bold: Boolean = false) =
        object : TextView(this) {
            // words in Lora, numbers in sans-serif
            override fun setText(t: CharSequence?, type: BufferType?) = super.setText(mixDigits(t), BufferType.SPANNABLE)
        }.apply {
            this.text = text
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            typeface = if (bold) Fonts.bold else Fonts.regular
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

    // Views that get rearranged when the phone rotates
    private lateinit var root: FrameLayout
    private lateinit var col: LinearLayout
    private lateinit var searchBtn: Button
    private lateinit var searchBar: LinearLayout

    private val voice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (res.resultCode == RESULT_OK && !text.isNullOrBlank()) {
            if (searchOverlay.visibility != View.VISIBLE) searchOverlay.visibility = View.VISIBLE
            ignoreText = true
            query.setText(text)
            query.setSelection(text.length)
            ignoreText = false
            doSearch()
        }
    }

    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(backupJson().toString(2).toByteArray()) }
            toast("Exported ${favs.size} songs and ${saved.size} loops")
        } catch (e: Exception) {
            toast("Export failed: ${e.message}")
        }
    }

    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            mergeBackup(JSONObject(text))
        } catch (e: Exception) {
            toast("That file isn't a LoopTube backup")
        }
    }

    private fun exportBackup() {
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
        try { exportFile.launch("looptube-backup-$day.json") } catch (e: Exception) { toast("Can't open the file picker") }
    }

    private fun importBackup() {
        try { importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) } catch (e: Exception) { toast("Can't open the file picker") }
    }

    private fun backupJson(): JSONObject {
        val songs = org.json.JSONArray()
        favs.forEach { songs.put(JSONObject().put("id", it.id).put("title", it.title)) }
        val loops = org.json.JSONArray()
        saved.forEach {
            loops.put(JSONObject().put("id", it.id).put("title", it.title).put("a", it.a.toDouble()).put("b", it.b.toDouble()).put("name", it.name))
        }
        val pls = org.json.JSONArray()
        playlists.forEach { pls.put(JSONObject().put("name", it.name).put("ids", org.json.JSONArray(it.ids))) }
        val st = JSONObject()
        stats.forEach { (k, v) -> st.put(k, org.json.JSONArray().put(v[0]).put(v[1])) }
        return JSONObject()
            .put("app", "LoopTube")
            .put("version", 1)
            .put("songs", songs)
            .put("loops", loops)
            .put("playlists", pls)
            .put("stats", st)
    }

    /** Adds what's in the backup to what's already here; nothing gets deleted. */
    private fun mergeBackup(o: JSONObject) {
        // also accept backups made before the app was renamed
        if (o.optString("app") !in setOf("LoopTube", "YouTube " + "Looper")) throw IllegalArgumentException()
        var newSongs = 0
        var newLoops = 0
        val songs = o.optJSONArray("songs") ?: org.json.JSONArray()
        for (i in 0 until songs.length()) {
            val j = songs.getJSONObject(i)
            val id = j.getString("id")
            if (favs.none { it.id == id }) { favs.add(Favorite(id, j.optString("title"))); newSongs++ }
        }
        val loops = o.optJSONArray("loops") ?: org.json.JSONArray()
        for (i in 0 until loops.length()) {
            val j = loops.getJSONObject(i)
            val l = SavedLoop(j.getString("id"), j.optString("title"), j.getDouble("a").toFloat(), j.getDouble("b").toFloat(), j.optString("name"))
            if (saved.none { it.id == l.id && abs(it.a - l.a) < 0.01f && abs(it.b - l.b) < 0.01f }) { saved.add(l); newLoops++ }
            if (favs.none { it.id == l.id }) { favs.add(Favorite(l.id, l.title)); newSongs++ }
        }
        val pls = o.optJSONArray("playlists") ?: org.json.JSONArray()
        for (i in 0 until pls.length()) {
            val j = pls.getJSONObject(i)
            val name = j.getString("name")
            val ids = j.optJSONArray("ids") ?: org.json.JSONArray()
            val p = playlists.firstOrNull { it.name.equals(name, true) } ?: Playlist(name, mutableListOf()).also { playlists.add(it) }
            for (k in 0 until ids.length()) { val id = ids.getString(k); if (id !in p.ids) p.ids.add(id) }
        }
        val st = o.optJSONObject("stats")
        st?.keys()?.forEach { k ->
            val a = st.getJSONArray(k)
            val cur = stats.getOrPut(k) { longArrayOf(0, 0) }
            cur[0] = maxOf(cur[0], a.getLong(0)); cur[1] = maxOf(cur[1], a.getLong(1))
        }
        store.saveFavorites(favs); store.save(saved); store.savePlaylists(playlists); store.saveStats(stats)
        renderFavs(); refresh()
        toast("Imported $newSongs new songs and $newLoops new loops")
    }

    private fun voiceSearch() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a song or artist")
        try {
            voice.launch(i)
        } catch (e: Exception) {
            toast("Voice search isn't available on this phone (needs the Google app)")
        }
    }
    private lateinit var searchOverlay: FrameLayout
    private lateinit var playerBox: FrameLayout
    private lateinit var titleRow: LinearLayout
    private lateinit var times: LinearLayout
    private lateinit var r1: LinearLayout
    private lateinit var r2: LinearLayout
    private lateinit var r3: LinearLayout
    private lateinit var r4: LinearLayout
    private lateinit var r5: LinearLayout
    private lateinit var favSection: LinearLayout
    private lateinit var loopStrip: android.widget.HorizontalScrollView
    private lateinit var loopChips: LinearLayout
    private var chipKey = ""
    private lateinit var unlockBtn: Button
    private var landMain: LinearLayout? = null
    private var landscape = false
    private var arrangedPlayer = false
    private lateinit var songsCol: LinearLayout
    private lateinit var songsScroll: ScrollView
    private lateinit var tabBar: LinearLayout
    private lateinit var tabNow: LinearLayout
    private lateinit var tabSongs: LinearLayout

    private fun tabButton(icon: Int, name: String, click: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null)
        isClickable = true
        setOnClickListener { click() }
        addView(ImageView(this@MainActivity).apply { setImageResource(icon) }, LinearLayout.LayoutParams(26.dp, 26.dp))
        addView(label(name, 13f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 2.dp })
    }

    /** Flat button with a white icon and an optional label. */
    inner class IconKey(icon: Int, private var color: Int, iconDp: Int, text: String?, labelFirst: Boolean = false) :
        LinearLayout(this@MainActivity) {
        val img = ImageView(this@MainActivity).apply { setImageResource(icon) }
        val txt = label(text ?: "", 18f, bold = true).apply { includeFontPadding = false; isSingleLine = true }
        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(8.dp, 0, 8.dp, 0)
            bg(color)
            val iv = LayoutParams(iconDp.dp, iconDp.dp)
            val tv = LayoutParams(-2, -2)
            if (text == null) txt.visibility = View.GONE
            if (labelFirst) {
                addView(txt, tv); addView(img, iv.apply { marginStart = 8.dp })
            } else {
                addView(img, iv); addView(txt, tv.apply { marginStart = 8.dp })
            }
        }
        fun bg(c: Int) { color = c; background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), bgShape(c), null) }
        fun icon(res: Int) { img.setImageResource(res); img.visibility = View.VISIBLE }
        fun tint(c: Int) { img.imageTintList = ColorStateList.valueOf(c) }
        fun text(t: String?) { txt.text = t ?: ""; txt.visibility = if (t == null) View.GONE else View.VISIBLE }
        private val bigIcon = iconDp
        private val mainIcon = icon
        private val label0 = text
        /** Icon to use in the tight landscape row (e.g. the circle arrow with "10" inside). */
        var compactIcon: Int? = null
        /** Landscape: icon only, no label, so nothing wraps or squashes. */
        fun compact(on: Boolean) {
            val d = if (on) 30 else bigIcon
            img.layoutParams = (img.layoutParams as LayoutParams).apply { width = d.dp; height = d.dp; marginStart = 0 }
            img.setImageResource(if (on) compactIcon ?: mainIcon else mainIcon)
            txt.visibility = if (on || label0 == null) View.GONE else View.VISIBLE
            if (!on && indexOfChild(txt) == 0) (img.layoutParams as LayoutParams).marginStart = 8.dp
            setPadding(if (on) 0 else 8.dp, 0, if (on) 0 else 8.dp, 0)
            requestLayout()
        }
    }

    private fun iconKey(icon: Int, color: Int = Colors.KEY, iconDp: Int = 30, text: String? = null, labelFirst: Boolean = false, click: () -> Unit) =
        IconKey(icon, color, iconDp, text, labelFirst).apply { setOnClickListener { click() } }

    /** Small flat icon in front of a text button or label. */
    private fun TextView.leadIcon(res: Int, tint: Int = Colors.INK, sizeDp: Int = 20) {
        val d = getDrawable(res)!!.mutate()
        d.setBounds(0, 0, sizeDp.dp, sizeDp.dp)
        d.setTint(tint)
        setCompoundDrawablesRelative(d, null, null, null)
        compoundDrawablePadding = 10.dp
    }

    /** 0 = Now playing, 1 = My songs */
    private fun showTab(i: Int) {
        if (!::songsScroll.isInitialized) return
        if (::tabBar.isInitialized && tabsHidden) {
            ui.removeCallbacks(rehideTabs)
            if (i == 1) slideTabs(true) else ui.postDelayed(rehideTabs, 1500)
        }
        scroll.visibility = if (i == 0) View.VISIBLE else View.GONE
        songsScroll.visibility = if (i == 1) View.VISIBLE else View.GONE
        listOf(tabNow, tabSongs).forEachIndexed { j, t ->
            val on = j == i
            (t.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (on) Colors.ACC else Colors.DIM)
            (t.getChildAt(1) as TextView).setTextColor(if (on) Colors.ACC else Colors.DIM)
            (t.getChildAt(1) as TextView).typeface = if (on) Fonts.bold else Fonts.regular
        }
        hideKeyboard()
    }
    private var recent = mutableListOf<Favorite>()
    private lateinit var recentList: LinearLayout
    private lateinit var recentSection: LinearLayout
    private lateinit var homeHint: TextView
    private lateinit var updateBtn: Button
    private var updating = false
    private var updateReady = false

    private fun keyRow(gap: Int, vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = gap.dp })
        }
    }

    private fun section(title: String, list: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(title, 20f, bold = true).apply { typeface = Fonts.serifBold })
        addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8.dp })
    }

    private fun buildUi(): View {
        root = FrameLayout(this).apply { setBackgroundColor(Colors.BG) }
        scroll = ScrollView(this).apply { isFillViewport = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(col)
        // two tabs: Now playing and My songs, with a bar at the bottom
        songsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 12.dp, 12.dp, 32.dp)
        }
        songsScroll = ScrollView(this).apply { addView(songsCol); visibility = View.GONE }
        pages = FrameLayout(this).apply {
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
            addView(songsScroll, FrameLayout.LayoutParams(-1, -1))
        }
        tabNow = tabButton(R.drawable.ic_play, "Now playing") { showTab(0) }
        tabSongs = tabButton(R.drawable.ic_note, "My songs") { showTab(1) }
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Colors.PANEL)
            addView(tabNow, LinearLayout.LayoutParams(0, -1, 1f))
            addView(tabSongs, LinearLayout.LayoutParams(0, -1, 1f))
        }
        // the pages leave room at the bottom for the tab bar, which floats over them,
        // so in comments view it can slide away (and peek back) without the page jumping
        root.addView(pages, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = 64.dp })
        root.addView(tabBar, FrameLayout.LayoutParams(-1, 64.dp, Gravity.BOTTOM))

        // search button on the main screen (opens the search screen)
        searchBtn = key("Search songs or paste a link", Colors.PANEL, 64, 18f) { openSearch() }.apply {
            leadIcon(R.drawable.ic_search, Colors.DIM, 24)
            setTextColor(Colors.DIM)
            typeface = Fonts.regular
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(18.dp, 0, 18.dp, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(searchBtn, LinearLayout.LayoutParams(0, -1, 1f))
            addView(iconKey(R.drawable.ic_mic, iconDp = 30) { voiceSearch() }, LinearLayout.LayoutParams(72.dp, -1).apply { marginStart = 8.dp })
        }

        // player
        playerBox = FrameLayout(this).apply { background = bgShape(0xFF000000.toInt(), 20); clipToOutline = true }
        playerView = YouTubePlayerView(this)
        playerBox.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        art = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFF000000.toInt())
            visibility = View.GONE
        }
        playerBox.addView(art, FrameLayout.LayoutParams(-1, -1))
        empty = label("Loading…", 17f, Colors.DIM).apply { gravity = Gravity.CENTER }
        playerBox.addView(empty, FrameLayout.LayoutParams(-1, -1))
        // tap the cover: left = back 10s, middle = play/pause, right = forward 10s.
        // The icons always show, see-through; they brighten for a moment when tapped.
        fun zone(icon: Int, action: () -> Unit) = FrameLayout(this).apply {
            val img = ImageView(this@MainActivity).apply {
                setImageResource(icon)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
                setPadding(12.dp, 12.dp, 12.dp, 12.dp)
                alpha = 0.6f
            }
            addView(img, FrameLayout.LayoutParams(60.dp, 60.dp, Gravity.CENTER))
            foreground = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, android.graphics.drawable.ColorDrawable(0xFFFFFFFF.toInt()))
            isClickable = true
            tag = img
            coverIcons.add(img)
            setOnClickListener {
                if (videoId == null) return@setOnClickListener
                // icons hidden: first tap just brings them back
                if (!coverIconsShown) { showCoverIcons(); return@setOnClickListener }
                action()
                img.animate().cancel()
                img.alpha = 1f
                img.scaleX = 0.85f; img.scaleY = 0.85f
                img.animate().scaleX(1f).scaleY(1f).alpha(0.6f).setStartDelay(250).setDuration(450).start()
                scheduleHideCoverIcons()
            }
        }
        // drawn on a full-screen layer above the page (under the menus), so the bird
        // can fly past the cover's edges and out toward you without being cut off
        loopGlow = LoopGlowView(this).apply { target = playerBox; isClickable = false; isFocusable = false }
        root.addView(loopGlow, 1, FrameLayout.LayoutParams(-1, -1))
        val playZone = zone(R.drawable.ic_play) { togglePlay() }
        coverPlayIcon = playZone.tag as ImageView
        coverZones = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(zone(R.drawable.ic_rew10) { skip(-10f) }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(playZone, LinearLayout.LayoutParams(0, -1, 1f))
            addView(zone(R.drawable.ic_ff10) { skip(10f) }, LinearLayout.LayoutParams(0, -1, 1f))
        }
        playerBox.addView(coverZones, FrameLayout.LayoutParams(-1, -1))

        // long song names scroll across like a news ticker, over and over
        nowText = label("", 17f, bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(16.dp)
            isSelected = true   // marquee only runs on a selected view
            setOnClickListener { toggleTitle() }
        }
        heartBtn = iconKey(R.drawable.ic_heart_border, Colors.PANEL, 28) { toggleFav() }
        dlBtn = iconKey(R.drawable.ic_download, Colors.PANEL, 28) { toggleDownload() }
        plBtn = iconKey(R.drawable.ic_playlist_add, Colors.PANEL, 28) { videoId?.let { pickPlaylists(it, title) } ?: toast("Pick a song first") }
        titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(nowText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(plBtn, LinearLayout.LayoutParams(60.dp, -1).apply { marginStart = 8.dp })
            addView(dlBtn, LinearLayout.LayoutParams(60.dp, -1).apply { marginStart = 8.dp })
            addView(heartBtn, LinearLayout.LayoutParams(60.dp, -1).apply { marginStart = 8.dp })
        }

        bar = LoopBar(this).apply {
            onSeek = { userSeek(it) }
            onChapterHold = { loopChapter(it) }
            onScrub = { t, x -> scrubBubble(t, x) }
        }

        curText = label("0:00.0", 18f)
        abText = label("", 18f, Colors.MARK, bold = true).apply {
            gravity = Gravity.CENTER; maxLines = 1
            typeface = Typeface.DEFAULT_BOLD   // "A 1:02.3  B 1:20.0" all in sans-serif
        }
        durText = label("0:00", 18f).apply { gravity = Gravity.END }
        times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(curText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(abText, LinearLayout.LayoutParams(0, -2, 2f))
            addView(durText, LinearLayout.LayoutParams(0, -2, 1f))
        }

        // big keys
        playBtn = iconKey(R.drawable.ic_play, iconDp = 48) { togglePlay() }
        loopBtn = iconKey(R.drawable.ic_loop_off, iconDp = 44) {
            if (songLoop) { setSongLoop(false); return@iconKey }   // tap turns whole-song loop off
            toggleLoop()
            // firm "click" when the loop turns on, a light tap when it turns off
            loopBtn.performHapticFeedback(
                if (loopOn && Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM
                else if (loopOn) android.view.HapticFeedbackConstants.LONG_PRESS
                else android.view.HapticFeedbackConstants.VIRTUAL_KEY
            )
        }
        // hold Loop: repeat the whole song instead of A to B
        loopBtn.setOnLongClickListener {
            if (!ready()) return@setOnLongClickListener true
            loopBtn.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            setSongLoop(!songLoop)
            true
        }
        toABig = iconKey(R.drawable.ic_to_a, iconDp = 40, text = "A") { backToA() }.apply {
            txt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            txt.typeface = Typeface.DEFAULT_BOLD
            // hold for a full second: back to the very beginning of the song.
            // (Android's normal long-press is very short, so a slow wet tap was counting as a hold.)
            var restarted = false
            val restart = Runnable {
                if (!ready()) return@Runnable
                restarted = true
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                userSeek(0f)
                if (!playing) togglePlay()
                toast("Back to the start")
            }
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { restarted = false; ui.postDelayed(restart, 1000) }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> ui.removeCallbacks(restart)
                }
                // after a restart, swallow the lift so it doesn't also jump to A
                if (restarted && e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                    v.isPressed = false
                    true
                } else false
            }
        }
        r1 = keyRow(12, toABig, playBtn, loopBtn)
        setABtn = key("Set A", Colors.MARK_DARK, size = 24f) { setA() }
        setBBtn = key("Set B", Colors.MARK_DARK, size = 24f) { setB() }
        listOf(setABtn, setBBtn).forEach {
            it.typeface = Fonts.regular // spans pick bold letter + regular time
            it.includeFontPadding = false
            it.setLineSpacing(0f, 0.95f)
        }
        // hold A or B to type an exact time
        setABtn.setOnLongClickListener { typeTime(true); true }
        setBBtn.setOnLongClickListener { typeTime(false); true }
        r2 = keyRow(12, setABtn, setBBtn)
        r3 = keyRow(8,
            key("A −½s", size = 16f) { nudge(true, -0.5f) },
            key("A +½s", size = 16f) { nudge(true, 0.5f) },
            key("B −½s", size = 16f) { nudge(false, -0.5f) },
            key("B +½s", size = 16f) { nudge(false, 0.5f) })
        r5 = keyRow(10,
            iconKey(R.drawable.ic_replay, iconDp = 32, text = "10s") { skip(-10f) }.apply { compactIcon = R.drawable.ic_rew10 },
            iconKey(R.drawable.ic_forward, iconDp = 32, text = "10s", labelFirst = true) { skip(10f) }.apply { compactIcon = R.drawable.ic_ff10 })
        r4 = keyRow(10,
            iconKey(R.drawable.ic_save_loop, iconDp = 28, text = "Save") { saveLoop() }.also { saveBtn = it },
            iconKey(R.drawable.ic_lock, iconDp = 26, text = "Lock") { lockOverlay.visibility = View.VISIBLE; hideKeyboard() })

        // this song's saved loops, right under the controls
        loopChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        loopStrip = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true   // lets the "no loops yet" box stretch to the full width
            addView(loopChips, android.widget.FrameLayout.LayoutParams(-2, -1))
            visibility = View.GONE
        }

        buildFlipCard()

        favList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        favSection = buildFavSection()
        songsCol.addView(favSection, LinearLayout.LayoutParams(-1, -2))
        updateBtn = key("⬆  Update available · tap to install", Colors.ACC, 56, 17f) { startUpdate() }.apply {
            setTextColor(Colors.ACC_INK)
            visibility = View.GONE
        }
        recentList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        recentSection = section("Recently played", recentList)
        homeHint = label("Search or tap the mic to find a song.\nSongs you play show up here.", 18f, Colors.DIM).apply {
            gravity = Gravity.CENTER
        }

        buildSearchOverlay()
        root.addView(searchOverlay, FrameLayout.LayoutParams(-1, -1))
        buildChaptersOverlay()
        root.addView(chaptersOverlay, FrameLayout.LayoutParams(-1, -1))

        // splash lock
        lockOverlay = FrameLayout(this).apply {
            setBackgroundColor(0xCC000000.toInt())
            isClickable = true
            visibility = View.GONE
        }
        unlockBtn = key("Locked · hold to unlock", Colors.PANEL, 100, 22f) { toast("Hold the button to unlock") }
        unlockBtn.setOnLongClickListener { lockOverlay.visibility = View.GONE; true }
        lockOverlay.addView(unlockBtn)
        root.addView(lockOverlay, FrameLayout.LayoutParams(-1, -1))

        // keep the landscape layout exactly one screen tall
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!landscape) fitPortraitPlayer()
            if (!landscape && showingComments) resizeCommentsCard()
            val m = landMain ?: return@addOnLayoutChangeListener
            if (searchOverlay.visibility == View.VISIBLE) return@addOnLayoutChangeListener
            val h = scroll.height - col.paddingTop - col.paddingBottom
            if (h > 0 && m.layoutParams.height != h) {
                m.layoutParams.height = h
                root.post { m.requestLayout() }
            }
        }
        return root
    }

    private fun buildSearchOverlay() {
        searchOverlay = FrameLayout(this).apply {
            setBackgroundColor(Colors.BG)
            isClickable = true
            visibility = View.GONE
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 12.dp, 12.dp, 0)
        }
        searchOverlay.addView(box, FrameLayout.LayoutParams(-1, -1))

        query = EditText(this).apply {
            typeface = Fonts.regular
            hint = "Search songs or paste a link"
            setHintTextColor(Colors.DIM)
            setTextColor(Colors.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            isSingleLine = true
            // keep the app visible above the keyboard in landscape
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            background = bgShape(Colors.PANEL)
            setPadding(16.dp, 0, 16.dp, 0)
            setOnEditorActionListener { _, action, ev ->
                if (action == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    doSearch(); true
                } else false
            }
        }
        val back = iconKey(R.drawable.ic_back, iconDp = 28) { closeSearch() }
        val go = iconKey(R.drawable.ic_mic, iconDp = 28) { voiceSearch() }
        // row 1: back, a wide search box, mic. row 2: Songs / Videos switch
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(back, LinearLayout.LayoutParams(56.dp, 60.dp))
            addView(query, LinearLayout.LayoutParams(0, 60.dp, 1f).apply { marginStart = 8.dp })
            addView(go, LinearLayout.LayoutParams(56.dp, 60.dp).apply { marginStart = 8.dp })
        }, LinearLayout.LayoutParams(-1, 60.dp))
        val songsTab = key("Songs", size = 16f) { setSearchMode(true) }
        val videosTab = key("Videos", size = 16f) { setSearchMode(false) }
        modeBtn = songsTab
        modeVideos = videosTab
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(songsTab, LinearLayout.LayoutParams(0, -1, 1f))
            addView(videosTab, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = 8.dp })
        }, LinearLayout.LayoutParams(-1, 44.dp).apply { topMargin = 10.dp })
        setSearchMode(musicMode, search = false)

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8.dp, 0, 24.dp)
        }
        suggest = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bgShape(Colors.PANEL)
            setPadding(6.dp, 6.dp, 6.dp, 6.dp)
            visibility = View.GONE
        }
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        list.add(suggest)
        list.add(results, top = 8)
        box.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))

        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                if (!ignoreText && query.hasFocus()) updateSuggestions()
            }
        })
        query.setOnFocusChangeListener { _, focused ->
            if (focused) {
                updateSuggestions()
            }
        }
        query.setOnClickListener { if (suggest.visibility != View.VISIBLE) updateSuggestions() }
    }

    private lateinit var chaptersOverlay: FrameLayout
    private lateinit var chapterRows: LinearLayout
    private lateinit var chapterScroll: ScrollView

    private fun buildChaptersOverlay() {
        chaptersOverlay = FrameLayout(this).apply {
            setBackgroundColor(Colors.BG)
            isClickable = true
            visibility = View.GONE
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 12.dp, 12.dp, 0)
        }
        chaptersOverlay.addView(box, FrameLayout.LayoutParams(-1, -1))
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(iconKey(R.drawable.ic_back, iconDp = 28) { chaptersOverlay.visibility = View.GONE }, LinearLayout.LayoutParams(64.dp, 64.dp))
            addView(label("Chapters", 22f, bold = true).apply { typeface = Fonts.serifBold }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 16.dp })
        }, LinearLayout.LayoutParams(-1, 64.dp))
        chapterRows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 12.dp, 0, 24.dp)
        }
        chapterScroll = ScrollView(this).apply { addView(chapterRows) }
        box.addView(chapterScroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    /** Big list of chapters: tap to jump there, 🔁 to loop that chapter. */
    private fun openChapters() {
        chapterRows.removeAllViews()
        val t = now()
        val currentIdx = chapters.indexOfLast { it.start <= t }
        var currentView: View? = null
        chapters.forEachIndexed { i, ch ->
            val end = if (i + 1 < chapters.size) chapters[i + 1].start else dur
            val cur = i == currentIdx
            val card = songCard(if (ch.title.isBlank()) "Chapter ${i + 1}" else keepFont(ch.title), "${fmt(ch.start, false)} – ${fmt(end, false)}", cur) {
                userSeek(ch.start)
                if (!playing) togglePlay()
                chaptersOverlay.visibility = View.GONE
            }
            val loopBtn = iconKey(R.drawable.ic_loop_on, Colors.MARK_DARK, 30) {
                chaptersOverlay.visibility = View.GONE
                loopChapter(i)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(card, LinearLayout.LayoutParams(0, -2, 1f))
                addView(loopBtn, LinearLayout.LayoutParams(80.dp, -1).apply { marginStart = 8.dp })
            }
            chapterRows.add(row, top = if (i == 0) 0 else 10)
            if (cur) currentView = row
        }
        chaptersOverlay.visibility = View.VISIBLE
        currentView?.let { v -> chapterScroll.post { chapterScroll.scrollTo(0, (v.top - 80.dp).coerceAtLeast(0)) } }
    }

    private var cameFromSearch = false

    /** Back from a song you picked in search: the same results again (no keyboard popping up). */
    private fun reopenResults() {
        cameFromSearch = false
        searchOverlay.visibility = View.VISIBLE
        suggest.visibility = View.GONE
        results.visibility = View.VISIBLE
        hideKeyboard()
    }

    private fun openSearch() {
        searchOverlay.visibility = View.VISIBLE
        query.requestFocus()
        query.selectAll()
        updateSuggestions()
        query.post {
            getSystemService(InputMethodManager::class.java)?.showSoftInput(query, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeSearch() {
        hideKeyboard()
        searchOverlay.visibility = View.GONE
        root.requestLayout()
    }

    /** Sets a row's buttons to a fixed height (portrait) or to fill the row (landscape). */
    private fun sizeRow(row: LinearLayout, heightDp: Int?) {
        for (i in 0 until row.childCount) {
            val b = row.getChildAt(i)
            val h = heightDp?.dp ?: 0
            b.minimumHeight = h
            (b as? Button)?.minHeight = h
            b.layoutParams = (b.layoutParams as LinearLayout.LayoutParams).apply { height = -1 }
        }
    }

    /**
     * Portrait: shrink the cover/video so Play, Loop and the A/B buttons
     * all fit on screen without scrolling.
     */
    private fun fitPortraitPlayer() {
        if (!arrangedPlayer || searchOverlay.visibility == View.VISIBLE || scroll.height == 0 || showingComments) return
        val lp = playerBox.layoutParams as? LinearLayout.LayoutParams ?: return
        val w = resources.displayMetrics.widthPixels - 24.dp
        // count the loop row even while comments hide it, so the cover doesn't jump in size
        val strip = if (loopStrip.visibility == View.VISIBLE || showingComments) 10.dp + 52.dp else 0
        val above = col.paddingTop + 64.dp + 12.dp +          // search, gap
            8.dp + 56.dp + 10.dp + 56.dp + 4.dp + times.height.coerceAtLeast(24.dp) + strip +
            14.dp + 88.dp + 10.dp + 80.dp + 8.dp               // Play/Loop, A/B, breathing room
        val target = (scroll.height - above).coerceIn(96.dp, (w * 9 / 16).coerceAtMost(420.dp))
        if (abs(lp.height - target) > 2) {
            lp.height = target
            root.post { playerBox.requestLayout() }
        }
    }

    private fun detach(vararg v: View) = v.forEach { (it.parent as? ViewGroup)?.removeView(it) }

    private fun arrange(land: Boolean) {
        landscape = land
        detach(searchBar, playerBox, titleRow, bar, times, loopStrip, r1, r2, r3, r4, r5, recentSection, homeHint, updateBtn, flipCard, flipHint, miniBar)
        // landscape has no comments: always come back to the controls side
        if (land && showingComments) {
            showingComments = false
            loopStrip.visibility = if (videoId != null) View.VISIBLE else View.GONE
            playerBox.visibility = View.VISIBLE
            playerBox.alpha = 1f
            loopGlow.paused = false
            titleRow.visibility = View.VISIBLE
            searchBar.visibility = View.VISIBLE
            miniBar.visibility = View.GONE
            setTabsHidden(false)
            renderRecent()
            cardFront.visibility = View.VISIBLE; cardBack.visibility = View.GONE
            cardFront.rotationY = 0f; cardBack.rotationY = 0f
            updateFlipHint()
        }
        val tabH = if (land) 56.dp else 64.dp
        tabBar.layoutParams = (tabBar.layoutParams as FrameLayout.LayoutParams).apply { height = tabH }
        if (!tabsHidden) pages.layoutParams = (pages.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = tabH }
        arrangedPlayer = videoId != null
        col.removeAllViews()
        landMain = null
        hideBars(land)
        // portrait: the cover is the play/pause + 10s pad, so the big key is "Back to A".
        // landscape: the cover is tiny, so Play/Pause gets its own big key too.
        playBtn.visibility = if (land) View.VISIBLE else View.GONE
        // tiny cover in landscape: hide the cover icons (the big buttons cover it there)
        coverZones.visibility = if (land) View.GONE else View.VISIBLE
        loopGlow.birdEnabled = !land   // landscape: glowing border only, no bird
        listOf(r4, r5).forEach { r -> for (k in 0 until r.childCount) (r.getChildAt(k) as? IconKey)?.compact(land) }
        for (k in 0 until r3.childCount) (r3.getChildAt(k) as? Button)?.apply {
            typeface = Typeface.DEFAULT_BOLD   // A/B nudges: all sans-serif
            maxLines = 1
            setPadding(2.dp, 0, 2.dp, 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (land) 15f else 16f)
        }
        empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (land) 11f else 17f)
        nowText.maxLines = if (land) 2 else 1
        val unlockW = minOf(resources.displayMetrics.widthPixels - 48.dp, 520.dp)
        unlockBtn.layoutParams = FrameLayout.LayoutParams(unlockW, 100.dp, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = if (land) 24.dp else 48.dp }

        if (!land) {
            col.setPadding(12.dp, 12.dp, 12.dp, 32.dp)
            val w = resources.displayMetrics.widthPixels - 24.dp
            col.add(updateBtn, height = 56.dp)
            col.add(searchBar, top = if (updateBtn.visibility == View.VISIBLE) 10 else 0, height = 64.dp)
            if (arrangedPlayer) {
                col.add(playerBox, top = 12, height = (w * 9 / 16).coerceAtMost(420.dp))
                col.add(titleRow, top = 8)
                titleRow.minimumHeight = 56.dp
                col.add(miniBar, top = 8, height = 46.dp)   // only shown on the comments side
                col.add(bar, top = 10, height = 56.dp)
                col.add(times, top = 4)
                col.add(loopStrip, top = 10, height = 52.dp)
                // main keys first (Play/Loop, then A/B), extras below
                // controls live on the front of a card; swipe it sideways to flip to comments
                cardFront.removeAllViews()
                listOf(r1 to 88, r2 to 80, r3 to 60, r4 to 64).forEachIndexed { i, (r, h) ->
                    sizeRow(r, h)
                    cardFront.addView(r, LinearLayout.LayoutParams(-1, h.dp).apply { if (i > 0) topMargin = 10.dp })
                }
                col.add(flipCard, top = 14, height = (88 + 80 + 60 + 64 + 30).dp)
                col.add(flipHint, top = 8)
                if (showingComments) root.post { applyCommentsLayout(animate = false) }
            }
            addLibrary()
        } else {
            col.setPadding(16.dp, 10.dp, 16.dp, 10.dp)
            if (!arrangedPlayer) {
                col.add(updateBtn, height = 56.dp)
                col.add(searchBar, top = if (updateBtn.visibility == View.VISIBLE) 10 else 0, height = 56.dp)
                addLibrary()
                scroll.scrollTo(0, 0)
                return
            }
            // top strip: small player, search, song name + heart
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(playerBox, LinearLayout.LayoutParams(100.dp, -1))
                addView(searchBar, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = 10.dp })
                addView(titleRow, LinearLayout.LayoutParams(0, -1, 1.1f).apply { marginStart = 12.dp })
            }
            // big keys: Play, Loop, Set A, Set B in one row
            sizeRow(r1, null); sizeRow(r2, null); sizeRow(r3, null); sizeRow(r4, null); sizeRow(r5, null)
            val keysBig = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(r1, LinearLayout.LayoutParams(0, -1, 1.5f))
                addView(r2, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = 12.dp })
            }
            // small keys: nudges + To A, Save, Lock
            val keysSmall = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(r3, LinearLayout.LayoutParams(0, -1, 4f))
                addView(r5, LinearLayout.LayoutParams(0, -1, 2f).apply { marginStart = 12.dp })
                addView(r4, LinearLayout.LayoutParams(0, -1, 2f).apply { marginStart = 12.dp })
            }
            val main = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(top, LinearLayout.LayoutParams(-1, 56.dp))
                addView(bar, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = 10.dp })
                addView(times, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 2.dp })
                addView(loopStrip, LinearLayout.LayoutParams(-1, 48.dp).apply { topMargin = 6.dp })
                addView(keysBig, LinearLayout.LayoutParams(-1, 0, 1.3f).apply { topMargin = 8.dp })
                addView(keysSmall, LinearLayout.LayoutParams(-1, 0, 0.9f).apply { topMargin = 10.dp })
            }
            val h = (if (scroll.height > 0) scroll.height else resources.displayMetrics.heightPixels - 56.dp) - 20.dp
            col.add(main, height = h)
            landMain = main
            col.add(updateBtn, top = 16, height = 56.dp)
            addLibrary()
        }
        scroll.scrollTo(0, 0)
    }

    /** Home screen lists: what you played recently, then your saved songs. */
    private fun addLibrary() {
        val rc = resumeCard
        if (!arrangedPlayer && rc != null) {
            (rc.parent as? ViewGroup)?.removeView(rc)
            col.add(rc, top = 16)
        }
        if (!arrangedPlayer && recent.isEmpty() && rc == null) col.add(homeHint, top = 40)
        if (recent.isNotEmpty()) col.add(recentSection, top = if (arrangedPlayer) 26 else 20)
    }

    private fun hideBars(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController ?: return
            if (on) {
                c.hide(WindowInsets.Type.systemBars())
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                c.show(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (on) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else 0
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val land = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (land != landscape) { arrange(land); refresh() }
    }

    // ---------- player ----------

    private fun setupPlayer() {
        // Keep the last few minutes of audio after it plays ("back buffer"). Some songs can't be
        // jumped into mid-file, so jumping back to A used to restart from 0:00; now A is still in memory.
        val loadControl = com.google.android.exoplayer2.DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 120_000, 1_500, 3_000)
            .setBackBuffer(240_000, true)
            .build()
        exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true
            )
            .build()
        exo.setSeekParameters(com.google.android.exoplayer2.SeekParameters.EXACT) // land exactly on A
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
                if (state == Player.STATE_READY) fixStart()
                if (state == Player.STATE_ENDED) {
                    val aa = a
                    if (loopOn && aa != null) { seek(aa); exo.play() }
                    else if (songLoop) { seek(0f); exo.play() }
                    else { playing = false; updateService() }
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

        // Not attaching the player to the screen's lifecycle on purpose: the library pauses YouTube's
        // player whenever the app goes to the background. We release it ourselves in onDestroy.
        playerView.enableBackgroundPlayback(true)
        playerView.addYouTubePlayerListener(object : AbstractYouTubePlayerListener() {
            override fun onReady(youTubePlayer: YouTubePlayer) {
                player = youTubePlayer
                pending?.invoke()
                pending = null
            }

            override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerConstants.PlayerState) {
                if (direct) return
                // buffering (e.g. right after looping back to A) keeps whatever state we were in
                if (state != PlayerConstants.PlayerState.BUFFERING) playing = state == PlayerConstants.PlayerState.PLAYING
                if (playing) curAt = SystemClock.elapsedRealtime()
                if (state == PlayerConstants.PlayerState.ENDED && loopOn && a != null) {
                    youTubePlayer.seekTo(a!!); youTubePlayer.play()
                } else if (state == PlayerConstants.PlayerState.ENDED && songLoop) {
                    youTubePlayer.seekTo(0f); youTubePlayer.play()
                }
                updateService()
                refresh()
            }

            override fun onCurrentSecond(youTubePlayer: YouTubePlayer, second: Float) {
                if (direct) return
                startTarget?.let { target ->
                    // first real position from YouTube's player after loading
                    if (second > 0f) {
                        startTarget = null
                        if (second < target - 0.25f) { youTubePlayer.seekTo(target); cur = target; curAt = SystemClock.elapsedRealtime(); lastSeekAt = curAt; return }
                    }
                }
                // ignore stale updates right after we jump back to A
                if (SystemClock.elapsedRealtime() - lastSeekAt < 350) return
                cur = second
                curAt = SystemClock.elapsedRealtime()
                // did the jump land where it should? YouTube's player sometimes snaps back
                // to an earlier point (even the very start) on some videos
                seekTarget?.let { target ->
                    if (second >= target - 0.4f) {
                        seekTarget = null
                        if (preRollMuted) { youTubePlayer.unMute(); preRollMuted = false }
                    } else if (seekTries < 2) {
                        seekTries++
                        youTubePlayer.seekTo(target)
                        lastSeekAt = SystemClock.elapsedRealtime()
                    } else if (!preRollMuted && target - second < 12f) {
                        // still early: play silently up to the target, so you only hear from A
                        youTubePlayer.mute()
                        preRollMuted = true
                    } else if (target - second >= 12f) {
                        seekTarget = null
                    }
                }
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
            if (direct && startTarget != null && playing && exo.playbackState == Player.STATE_READY) {
                val target = startTarget!!
                if (now() < target - 0.25f) seek(target)
                if (SystemClock.elapsedRealtime() - startTargetAt > 3000) startTarget = null
            }
            if (loopOn && playing && aa != null && bb != null && bb > aa && now() >= bb) {
                seek(aa)
                jumpAt = SystemClock.elapsedRealtime()
            }
            if (direct) smoothLoopVolume(aa, bb)
            seekTarget?.let { target ->
                if (direct && exo.playbackState == Player.STATE_READY && SystemClock.elapsedRealtime() - seekAt > 250) {
                    if (now() < target - 0.4f && seekTries < 2) {
                        seekTries++
                        seekAt = SystemClock.elapsedRealtime()
                        exo.seekTo((target * 1000).toLong())
                    } else seekTarget = null
                }
            }
            if (playing && SystemClock.elapsedRealtime() - lastStateSave > 5000) saveState()
            curText.text = fmt(now(), true)
            bar.position = now()
            bar.invalidate()
            ui.postDelayed(this, if (direct) 20L else 40L)
        }
    }

    /**
     * Smooth loop jump (ad-free player): quick fade-out just before B,
     * then a quick fade-in after jumping back to A, so there's no click.
     */
    private fun smoothLoopVolume(aa: Float?, bb: Float?) {
        val fadeOut = 0.08f
        val fadeIn = 0.12f
        val since = (SystemClock.elapsedRealtime() - jumpAt) / 1000f
        var v = if (since < fadeIn) since / fadeIn else 1f
        if (loopOn && playing && aa != null && bb != null && bb - aa > 0.6f) {
            val rem = bb - now()
            if (rem in 0f..fadeOut) v = minOf(v, rem / fadeOut)
        }
        v = v.coerceIn(0f, 1f)
        if (abs(exo.volume - v) > 0.01f) exo.volume = v
    }

    private var startTarget: Float? = null
    private var startTargetAt = 0L

    /** If a song started noticeably before where it should (A, or the resume spot), nudge it there once. */
    private fun fixStart() {
        val target = startTarget ?: return
        if (now() < target - 0.25f) seek(target)
    }

    /** Back to A (or the start if A isn't set), and keep playing. */
    private fun backToA() {
        if (!ready()) return
        seek(a ?: 0f)
        if (!playing) togglePlay()
    }

    /** A jump you made yourself: landing outside the A–B section turns Loop off. */
    private fun userSeek(t: Float) {
        startTarget = null
        val aa = a
        val bb = b
        if (loopOn && aa != null && bb != null && (t < aa - 0.05f || t > bb)) {
            loopOn = false
            toast("Loop off")
        }
        seek(t)
        refresh()
    }

    /** Jump back or forward by a few seconds. */
    // ---------- media controls (notification + lock screen) ----------

    private fun setupMedia() {
        val ms = android.media.session.MediaSession(this, "YouTubeLooper")
        ms.setCallback(object : android.media.session.MediaSession.Callback() {
            override fun onPlay() { if (!playing) togglePlay() }
            override fun onPause() { if (playing) togglePlay() }
            override fun onSeekTo(pos: Long) { userSeek(pos / 1000f) }
            override fun onSkipToNext() { skip(10f) }
            override fun onSkipToPrevious() { skip(-10f) }
            override fun onCustomAction(action: String, extras: Bundle?) { mediaAction(action) }
        })
        MediaHub.session = ms
        MediaHub.onAction = { mediaAction(it) }
    }

    private fun mediaAction(a: String) {
        when (a) {
            "rew" -> skip(-10f)
            "ff" -> skip(10f)
            "toggle" -> togglePlay()
            "loop" -> toggleLoop()
        }
        pushMedia()
    }

    private fun pushMedia(pos: Float? = null) {
        val ms = MediaHub.session ?: return
        if (videoId == null) return
        MediaHub.title = title
        MediaHub.playing = playing
        MediaHub.loopOn = loopOn
        ms.isActive = true
        val st = android.media.session.PlaybackState.Builder()
            .setActions(
                android.media.session.PlaybackState.ACTION_PLAY or android.media.session.PlaybackState.ACTION_PAUSE or
                    android.media.session.PlaybackState.ACTION_PLAY_PAUSE or android.media.session.PlaybackState.ACTION_SEEK_TO
            )
            .setState(
                if (playing) android.media.session.PlaybackState.STATE_PLAYING else android.media.session.PlaybackState.STATE_PAUSED,
                ((pos ?: now()) * 1000).toLong(),
                if (playing) 1f else 0f
            )
            .addCustomAction(android.media.session.PlaybackState.CustomAction.Builder("rew", "Back 10s", R.drawable.ic_rew10).build())
            .addCustomAction(android.media.session.PlaybackState.CustomAction.Builder("ff", "Forward 10s", R.drawable.ic_ff10).build())
            .addCustomAction(
                android.media.session.PlaybackState.CustomAction.Builder(
                    "loop", if (loopOn) "Loop on" else "Loop off",
                    if (loopOn) R.drawable.ic_loop_on else R.drawable.ic_loop_off
                ).build()
            )
            .build()
        ms.setPlaybackState(st)
        val aa = a
        val bb = b
        val md = android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, title.ifBlank { "LoopTube" })
            .putString(
                android.media.MediaMetadata.METADATA_KEY_ARTIST,
                if (loopOn && aa != null && bb != null) "Looping ${fmt(aa, false)} – ${fmt(bb, false)}" else "LoopTube"
            )
        if (dur > 0f) md.putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, (dur * 1000).toLong())
        MediaHub.art?.let { md.putBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        ms.setMetadata(md.build())
        MediaHub.holdWake(this, playing)
        MediaHub.repost(this)
    }

    private fun loadNotificationArt(id: String) {
        io.execute {
            try {
                val off = offline.get(id)
                val bmp = if (off?.thumb != null) BitmapFactory.decodeFile(off.thumb.path) else {
                    val req = okhttp3.Request.Builder().url("https://i.ytimg.com/vi/$id/hqdefault.jpg").build()
                    http.newCall(req).execute().use { r -> r.body?.byteStream()?.let { BitmapFactory.decodeStream(it) } }
                }
                if (bmp != null) ui.post { if (videoId == id) { MediaHub.art = bmp; pushMedia() } }
            } catch (e: Exception) { }
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("state", MODE_PRIVATE)
        if (prefs.getBoolean("askedNotif", false)) return
        prefs.edit().putBoolean("askedNotif", true).apply()
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
    }

    // ---------- resume where you left off ----------

    private fun saveState() {
        val id = videoId ?: return
        lastStateSave = SystemClock.elapsedRealtime()
        getSharedPreferences("state", MODE_PRIVATE).edit()
            .putString("id", id)
            .putString("title", title)
            .putFloat("pos", now())
            .putFloat("a", a ?: -1f)
            .putFloat("b", b ?: -1f)
            .putBoolean("loop", loopOn)
            .putFloat("dur", dur)
            .apply()
    }

    private var resumeCard: View? = null

    /** Home screen card: "Continue where you left off" with a big Resume button. */
    private fun restoreState() {
        val st = getSharedPreferences("state", MODE_PRIVATE)
        val id = st.getString("id", null) ?: return
        val t = st.getString("title", "") ?: ""
        val pos = st.getFloat("pos", 0f)
        val total = st.getFloat("dur", 0f)
        val aa = st.getFloat("a", -1f).takeIf { it >= 0f }
        val bb = st.getFloat("b", -1f).takeIf { it >= 0f }
        val loop = st.getBoolean("loop", false) && aa != null && bb != null

        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = bgShape(0xFF000000.toInt(), 12)
            clipToOutline = true
        }
        val off = offline.get(id)
        if (off?.thumb != null) BitmapFactory.decodeFile(off.thumb.path)?.let { thumb.setImageBitmap(it) }
        else loadThumb("https://i.ytimg.com/vi/$id/hqdefault.jpg", thumb)

        val details = buildList {
            add(if (total > 0f) "Paused at ${fmt(pos, false)} of ${fmt(total, false)}" else "Paused at ${fmt(pos, false)}")
            if (aa != null && bb != null) add("Loop ${fmt(aa, true)} – ${fmt(bb, true)}${if (loop) " (on)" else ""}")
            if (off != null) add("✓ Offline")
        }.joinToString("\n")

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Continue where you left off", 15f, Colors.DIM).apply { typeface = Fonts.serif })
            addView(label(keepFont(t.ifBlank { "Your last song" }), 18f, bold = true).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 2.dp })
            addView(label(details, 15f, Colors.DIM), LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4.dp })
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(thumb, LinearLayout.LayoutParams(104.dp, 104.dp))
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 14.dp })
        }
        val resume = iconKey(R.drawable.ic_play, Colors.ACC, 34, "Resume") {
            load(id, t, aa, bb, startAt = pos, autoplay = true)
            loopOn = loop
            refresh()
        }.apply {
            txt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            txt.setTextColor(Colors.ACC_INK)
            tint(Colors.ACC_INK)
        }
        resumeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bgShape(Colors.PANEL, 20)
            setPadding(14.dp, 14.dp, 14.dp, 14.dp)
            addView(top)
            addView(resume, LinearLayout.LayoutParams(-1, 72.dp).apply { topMargin = 14.dp })
        }
        arrange(landscape)
    }

    // ---------- offline songs ----------

    private fun toggleDownload() {
        val id = videoId ?: run { toast("Pick a song first"); return }
        if (downloadingId != null) { toast("Already downloading a song…"); return }
        if (offline.has(id)) {
            val now = SystemClock.elapsedRealtime()
            if (now - dlConfirmAt > 4000) {
                dlConfirmAt = now
                toast("Saved offline. Tap ✓ again to remove the offline copy")
                return
            }
            dlConfirmAt = 0L
            offline.delete(id)
            toast("Offline copy removed")
            refresh(); renderFavs()
            return
        }
        downloadingId = id
        dlPct = 0
        refresh()
        val t = title
        io.execute {
            try {
                val song = offline.download(id) { p -> ui.post { dlPct = p; refresh() } }
                ui.post {
                    downloadingId = null
                    addSong(id, t.ifBlank { song.title })
                    toast("Saved for offline ✓")
                    refresh(); renderFavs()
                }
            } catch (e: Throwable) {
                ui.post {
                    downloadingId = null
                    toast("Download failed: ${e.message ?: e.javaClass.simpleName}")
                    refresh()
                }
            }
        }
    }

    private fun checkForUpdate() {
        io.execute {
            val build = Updater.newerBuild(this) ?: return@execute
            ui.post {
                updateBtn.text = "⬆  Update available (build $build) · tap to install"
                updateReady = true
                updateBtn.visibility = if (showingComments) View.GONE else View.VISIBLE
                arrange(landscape)
            }
        }
    }

    private fun startUpdate() {
        if (updating) return
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Allow LoopTube to install updates, then come back and tap Update again")
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))
            )
            return
        }
        updating = true
        updateBtn.text = "Downloading update…"
        io.execute {
            try {
                Updater.install(this)
                ui.post { updateBtn.text = "Installing… the app will restart" }
            } catch (e: Exception) {
                ui.post {
                    updating = false
                    updateBtn.text = "⬆  Update failed · tap to try again"
                    toast("Update failed: ${e.message}")
                }
            }
        }
    }

    private fun skip(by: Float) {
        if (!ready()) return
        val max = if (dur > 0f) dur - 0.5f else Float.MAX_VALUE
        userSeek((now() + by).coerceIn(0f, max))
    }

    // where the last jump was meant to land, so we can check it really got there
    private var seekTarget: Float? = null
    private var seekAt = 0L
    private var seekTries = 0
    private var preRollMuted = false

    private fun seek(t: Float) {
        if (videoId == null) return
        seekTarget = t
        seekAt = SystemClock.elapsedRealtime()
        seekTries = 0
        if (direct) {
            exo.seekTo((t * 1000).toLong())
        } else {
            val p = player ?: return
            p.seekTo(t)
            cur = t
            curAt = SystemClock.elapsedRealtime()
            lastSeekAt = curAt
        }
        pushMedia(t)
    }

    private fun load(id: String, t: String, a0: Float? = null, b0: Float? = null, startAt: Float? = null, autoplay: Boolean = true) {
        if (id == videoId && a0 != null && b0 != null && startAt == null && dur > 0f) {
            // this song is already loaded: just switch to that loop
            showTab(0)
            val switching = loopOn && playing
            a = a0; b = b0; loopOn = true
            seek(a0)
            if (!playing) togglePlay()
            expandedId = null
            refresh(); renderFavs()
            if (switching) loopGlow.replay()
            return
        }
        val token = ++loadToken
        cameFromSearch = false
        loopGlow.newSong()
        showTab(0)
        seekTarget = null
        if (preRollMuted) { player?.unMute(); preRollMuted = false }
        videoId = id
        expandedId = null // close any open song in My songs
        val stat = stats.getOrPut(id) { longArrayOf(0, 0) }
        stat[0]++
        stat[1] = System.currentTimeMillis()
        store.saveStats(stats)
        chapters = emptyList()
        recent.removeAll { it.id == id }
        recent.add(0, Favorite(id, t.ifBlank { favs.firstOrNull { it.id == id }?.title ?: "" }))
        while (recent.size > 15) recent.removeAt(recent.size - 1)
        store.saveRecent(recent)
        val firstSong = !arrangedPlayer
        title = t
        a = a0
        b = b0
        loopOn = a0 != null && b0 != null
        dur = 0f
        val at = startAt ?: a0 ?: 0f
        startTarget = if (at > 0.5f) at else null
        startTargetAt = SystemClock.elapsedRealtime()
        cur = at
        playing = false
        MediaHub.art = null
        exo.stop()
        player?.pause()
        art.setImageDrawable(null)
        art.visibility = View.GONE
        empty.text = "Loading…"
        empty.visibility = View.VISIBLE
        closeSearch()
        if (firstSong) arrange(landscape)
        refresh()
        renderFavs()
        renderRecent()
        scroll.smoothScrollTo(0, 0)
        loadNotificationArt(id)
        val off = offline.get(id)
        if (off != null) {
            startLocal(off, at, autoplay)
            return
        }
        io.execute {
            try {
                val r = DirectAudio.resolve(id)
                ui.post { if (token == loadToken) startDirect(r, at, autoplay) }
            } catch (e: Throwable) {
                ui.post { if (token == loadToken) startEmbed(id, at, autoplay) }
                val ch = DirectAudio.chapters(id)
                ui.post { if (token == loadToken) { chapters = ch; refresh() } }
            }
        }
    }

    /** Ad-free: play the raw audio ourselves. */
    private fun startDirect(r: Resolved, at: Float, autoplay: Boolean = true) {
        direct = true
        chapters = r.chapters
        if (title.isBlank()) title = r.title
        exo.setMediaSource(DirectAudio.mediaSource(r))
        exo.prepare()
        exo.seekTo((at * 1000).toLong())
        exo.playWhenReady = autoplay
        playerView.visibility = View.INVISIBLE
        empty.visibility = View.GONE
        art.visibility = View.VISIBLE
        r.thumb?.let { loadThumb(it, art) }
        refresh()
    }

    /** Fallback: YouTube's own player (may show ads). */
    private fun startEmbed(id: String, at: Float, autoplay: Boolean = true) {
        direct = false
        exo.stop()
        art.visibility = View.GONE
        playerView.visibility = View.VISIBLE
        val p = player
        if (p == null) {
            pending = { startEmbed(id, at, autoplay) }
            return
        }
        cur = at
        curAt = SystemClock.elapsedRealtime()
        lastSeekAt = curAt
        if (autoplay) p.loadVideo(id, at) else p.cueVideo(id, at)
        empty.visibility = View.GONE
        if (title.isBlank()) fetchTitle(id)
        refresh()
    }

    /** Play a song saved on the phone. */
    private fun startLocal(off: OfflineSong, at: Float, autoplay: Boolean) {
        direct = true
        chapters = off.chapters
        if (title.isBlank()) title = off.title
        val src = com.google.android.exoplayer2.source.ProgressiveMediaSource.Factory(
            com.google.android.exoplayer2.upstream.DefaultDataSource.Factory(this)
        ).createMediaSource(com.google.android.exoplayer2.MediaItem.fromUri(android.net.Uri.fromFile(off.file)))
        exo.setMediaSource(src)
        exo.prepare()
        exo.seekTo((at * 1000).toLong())
        exo.playWhenReady = autoplay
        playerView.visibility = View.INVISIBLE
        empty.visibility = View.GONE
        art.visibility = View.VISIBLE
        off.thumb?.let { f -> BitmapFactory.decodeFile(f.path)?.let { art.setImageBitmap(it) } }
        refresh()
    }

    private fun updateService() {
        // once a song has played, keep the controls up (also while paused)
        val want = videoId != null && (playing || serviceOn)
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

    /** Whole-song repeat (hold the Loop button). Turning it on clears A and B. */
    private var songLoop = false

    private fun setSongLoop(on: Boolean) {
        songLoop = on
        if (on) { loopOn = false; a = null; b = null }   // whole-song repeat clears A and B
        if (on && !playing) togglePlay()
        toast(if (on) "Looping the whole song" else "Song loop off")
        refresh()
    }

    private fun toggleLoop() {
        if (songLoop) songLoop = false   // switching to A-to-B looping
        val aa = a
        val bb = b
        if (aa == null || bb == null) { toast("Set A and B first"); return }
        loopOn = !loopOn
        if (loopOn) {
            // turning Loop back on: if you're outside A–B, go straight to A and play the loop
            val t = now()
            if (t < aa - 0.05f || t > bb) seek(aa)
            if (!playing) togglePlay()
        }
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

    /** Big bold letter, with the time (or "tap to set") small underneath. */
    // ---------- swipe to flip: controls <-> comments (portrait) ----------

    private lateinit var flipCard: FrameLayout
    private lateinit var cardFront: LinearLayout
    private lateinit var cardBack: LinearLayout
    private lateinit var commentList: LinearLayout
    private lateinit var commentScroll: ScrollView
    private lateinit var commentCount: TextView
    private lateinit var flipHint: LinearLayout
    private var showingComments = false
    private var flipping = false
    private var commentsFor: String? = null
    private var commentsNext: org.schabi.newpipe.extractor.Page? = null
    private var commentsLoading = false
    private val TIME_RE = Regex("""(?<![\d:])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?![\d:])""")

    /** A card that turns over when you swipe it sideways; taps still reach the buttons on it. */
    inner class FlipFrame : FrameLayout(this@MainActivity) {
        private var x0 = 0f
        private var y0 = 0f
        private var swiping = false
        private val slop = android.view.ViewConfiguration.get(this@MainActivity).scaledTouchSlop
        private fun sideways(e: android.view.MotionEvent): Boolean {
            val dx = e.x - x0; val dy = e.y - y0
            return abs(dx) > slop * 2 && abs(dx) > abs(dy) * 1.6f
        }
        override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; swiping = false }
                android.view.MotionEvent.ACTION_MOVE -> if (sideways(e)) {
                    swiping = true; parent?.requestDisallowInterceptTouchEvent(true); return true
                }
            }
            return false
        }
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; swiping = false }
                android.view.MotionEvent.ACTION_MOVE -> if (!swiping && sideways(e)) {
                    swiping = true; parent?.requestDisallowInterceptTouchEvent(true)
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = e.x - x0
                    if (swiping && abs(dx) > 50.dp) flipPanel(dx < 0)
                    swiping = false
                }
                android.view.MotionEvent.ACTION_CANCEL -> swiping = false
            }
            return true
        }
    }

    private lateinit var miniBar: LinearLayout
    private lateinit var miniPlay: IconKey

    // ---------- bottom tabs: hidden in comments view, peek up near the bottom edge ----------

    private var tabsHidden = false
    private lateinit var pages: FrameLayout
    private val rehideTabs = Runnable { if (showingComments && songsScroll.visibility != View.VISIBLE && !landscape) slideTabs(false) }

    private fun setTabsHidden(hide: Boolean) {
        if (hide == tabsHidden) return
        tabsHidden = hide
        ui.removeCallbacks(rehideTabs)
        slideTabs(!hide)
        // comments view: the page reaches the very bottom; otherwise it stops above the tabs
        pages.layoutParams = (pages.layoutParams as FrameLayout.LayoutParams).apply {
            bottomMargin = if (hide) 0 else tabBar.layoutParams.height
        }
    }

    /** Slide the tab bar up into view or down out of it. */
    private fun slideTabs(show: Boolean) {
        tabBar.animate().cancel()
        if (show) {
            if (tabBar.visibility == View.VISIBLE && tabBar.translationY == 0f) return
            tabBar.visibility = View.VISIBLE
            tabBar.translationY = tabBar.height.toFloat().coerceAtLeast(64.dp.toFloat())
            tabBar.animate().translationY(0f).setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        } else {
            if (tabBar.visibility != View.VISIBLE) return
            tabBar.animate().translationY(tabBar.height.toFloat()).setDuration(220)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction {
                    tabBar.visibility = View.GONE
                    tabBar.translationY = 0f
                }.start()
        }
    }

    /** Finger near the bottom of the screen in comments view: show the tabs for a few seconds. */
    private fun peekTabs() {
        slideTabs(true)
        ui.removeCallbacks(rehideTabs)
        ui.postDelayed(rehideTabs, 3000)
    }

    private val rootLoc = IntArray(2)
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (tabsHidden && showingComments && !landscape &&
            (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN || ev.actionMasked == android.view.MotionEvent.ACTION_MOVE)
        ) {
            root.getLocationInWindow(rootLoc)
            val bottom = rootLoc[1] + root.height
            if (ev.y > bottom - 80.dp) peekTabs()
            else if (tabBar.visibility == View.VISIBLE && ev.actionMasked == android.view.MotionEvent.ACTION_DOWN &&
                ev.y < bottom - tabBar.height - 8.dp) { ui.removeCallbacks(rehideTabs); ui.postDelayed(rehideTabs, 1200) }
        }
        return super.dispatchTouchEvent(ev)
    }

    private lateinit var miniA: Button
    private lateinit var miniB: Button
    private lateinit var miniLoop: IconKey

    /** Slim "A | −10 | play/pause | +10 | B | Loop" strip above the seek bar while comments are open. */
    private fun buildMiniBar() {
        fun divider() = View(this).apply { setBackgroundColor(0x33FFFFFF) }
        fun abKey(letter: String, set: () -> Unit, type: () -> Unit) = key(letter, Colors.PANEL, 46, 19f) { set() }.apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, 0)
            setOnLongClickListener { type(); true }   // hold: type an exact time, like the big A/B buttons
        }
        miniA = abKey("A", { setA() }, { typeTime(true) })
        miniB = abKey("B", { setB() }, { typeTime(false) })
        miniPlay = iconKey(R.drawable.ic_play, Colors.PANEL, 28) { togglePlay() }
        miniLoop = iconKey(R.drawable.ic_loop_off, Colors.PANEL, 24) {
            if (songLoop) setSongLoop(false) else toggleLoop()
            miniLoop.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        }.apply {
            setOnLongClickListener {
                if (ready()) { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); setSongLoop(!songLoop) }
                true
            }
        }
        val parts = listOf<View>(
            miniA,
            iconKey(R.drawable.ic_rew10, Colors.PANEL, 26) { skip(-10f) },
            miniPlay,
            iconKey(R.drawable.ic_ff10, Colors.PANEL, 26) { skip(10f) },
            miniB,
            miniLoop,
        )
        miniBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bgShape(Colors.PANEL, 16)
            clipToOutline = true
            visibility = View.GONE
            parts.forEachIndexed { i, v ->
                if (i > 0) addView(divider(), LinearLayout.LayoutParams(1.dp, 22.dp))
                addView(v, LinearLayout.LayoutParams(0, -1, 1f))
            }
        }
    }

    /** Keep the strip's A, B, play and loop in step with the big controls. */
    private fun refreshMiniBar() {
        if (!::miniPlay.isInitialized) return
        miniPlay.icon(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        fun ab(btn: Button, set: Boolean) {
            val (bg, ink) = when {
                !set -> Colors.PANEL to Colors.DIM
                loopOn -> Colors.MARK to Colors.MARK_INK
                else -> Colors.SET to Colors.ACC_INK
            }
            btn.background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), android.graphics.drawable.ColorDrawable(bg), null)
            btn.setTextColor(ink)
        }
        ab(miniA, a != null)
        ab(miniB, b != null)
        val on = loopOn || songLoop
        miniLoop.icon(when { songLoop -> R.drawable.ic_repeat_one; loopOn -> R.drawable.ic_loop_ab; else -> R.drawable.ic_loop_off })
        miniLoop.background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), android.graphics.drawable.ColorDrawable(if (on) Colors.MARK else Colors.PANEL), null)
        miniLoop.tint(if (on) Colors.MARK_INK else Colors.INK)
    }

    private fun buildFlipCard() {
        buildMiniBar()
        cardFront = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        commentCount = label("", 14f, Colors.DIM)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp, 12.dp, 16.dp, 6.dp)
            addView(label("Comments", 19f, bold = true).apply { typeface = Fonts.serifBold })
            addView(commentCount, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 10.dp })
        }
        commentList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14.dp, 4.dp, 14.dp, 14.dp)
        }
        commentScroll = ScrollView(this).apply {
            addView(commentList)
            isVerticalScrollBarEnabled = true
            isNestedScrollingEnabled = true   // scroll the comments, not the whole page, when dragging inside
            setOnScrollChangeListener { v, _, y, _, _ ->
                val child = (v as ScrollView).getChildAt(0) ?: return@setOnScrollChangeListener
                if (y + v.height > child.height - 400.dp && !commentsLoading && commentsNext != null) loadComments(false)
            }
        }
        cardBack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bgShape(Colors.PANEL, 20)
            visibility = View.GONE
            addView(header)
            addView(commentScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        flipCard = FlipFrame().apply {
            addView(cardFront, FrameLayout.LayoutParams(-1, -1))
            addView(cardBack, FrameLayout.LayoutParams(-1, -1))
        }
        val cam = 9000 * resources.displayMetrics.density
        cardFront.cameraDistance = cam
        cardBack.cameraDistance = cam
        flipHint = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        updateFlipHint()
    }

    /** Two little dots and a hint under the card. */
    private fun updateFlipHint() {
        flipHint.removeAllViews()
        for (i in 0..1) {
            val on = (i == 1) == showingComments
            flipHint.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (on) Colors.INK else 0x55FFFFFF) }
            }, LinearLayout.LayoutParams(7.dp, 7.dp).apply { if (i > 0) marginStart = 6.dp })
        }
        flipHint.addView(label(if (showingComments) "Swipe for control view" else "Swipe for comment view", 12f, Colors.DIM),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = 10.dp })
    }

    /** Turn the card over (3D flip) between the controls and the comments. */
    private fun flipPanel(toLeft: Boolean) {
        if (flipping || landscape || videoId == null) return
        flipping = true
        val from = if (showingComments) cardBack else cardFront
        val to = if (showingComments) cardFront else cardBack
        val dir = if (toLeft) -1f else 1f
        flipCard.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        from.animate().rotationY(90f * dir).setDuration(150)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction {
                from.visibility = View.GONE
                from.rotationY = 0f
                to.rotationY = -90f * dir
                to.visibility = View.VISIBLE
                to.animate().rotationY(0f).setDuration(170)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .withEndAction { flipping = false }.start()
            }.start()
        showingComments = !showingComments
        updateFlipHint()
        applyCommentsLayout(animate = true)
        if (showingComments && commentsFor != videoId) loadComments(true)
    }

    /**
     * Comments side: the cover/video, song row and saved-loops row step away, leaving the seek bar
     * and times on top, and the comments card fills the rest of the screen. Controls side: all back.
     */
    private fun applyCommentsLayout(animate: Boolean) {
        if (landscape) return
        if (animate) android.transition.TransitionManager.beginDelayedTransition(col,
            android.transition.TransitionSet()
                .addTransition(android.transition.ChangeBounds())
                .addTransition(android.transition.Fade())
                .setDuration(320).setInterpolator(android.view.animation.DecelerateInterpolator()))
        val c = showingComments
        val hasSong = videoId != null
        searchBar.visibility = if (c) View.GONE else View.VISIBLE
        updateBtn.visibility = if (c || !updateReady) View.GONE else View.VISIBLE
        // the cover shrinks to a 1-pixel, see-through sliver rather than vanishing, so YouTube's
        // player (when it's the one playing) doesn't think it's been hidden and stop
        playerBox.visibility = View.VISIBLE
        playerBox.alpha = if (c) 0f else 1f
        if (c) (playerBox.layoutParams as? LinearLayout.LayoutParams)?.let { it.height = 1; it.topMargin = 0; playerBox.layoutParams = it }
        else (playerBox.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin = 12.dp; playerBox.layoutParams = it }
        // the golden border hides at once (it used to sweep over the comments mid-flip)
        // and fades back in after the cover has settled
        if (c) loopGlow.paused = true
        else ui.postDelayed({ if (!showingComments) loopGlow.paused = false }, 360)
        titleRow.visibility = if (c) View.GONE else View.VISIBLE
        miniBar.visibility = if (c) View.VISIBLE else View.GONE
        // bottom tabs slide away while reading comments (they peek back when your finger nears the bottom)
        setTabsHidden(c)
        // and the page's bottom padding tightens so the comments run nearly to the edge
        col.setPadding(col.paddingLeft, col.paddingTop, col.paddingRight, if (c) 6.dp else 32.dp)
        recentSection.visibility = if (c || recent.none { it.id != videoId }) View.GONE else View.VISIBLE
        loopStrip.visibility = if (c || !hasSong) View.GONE else View.VISIBLE
        resizeCommentsCard()
        if (c) scroll.smoothScrollTo(0, 0) else fitPortraitPlayer()
    }

    private fun resizeCommentsCard() {
        val c = showingComments
        (flipCard.layoutParams as? LinearLayout.LayoutParams)?.let {
            val want = if (c) {
                // everything on screen except: seek bar + times, the hint under the card (bottom tabs are outside)
                val used = col.paddingTop + 8.dp + 46.dp + 10.dp + 56.dp + 4.dp + times.height.coerceAtLeast(24.dp) +
                    14.dp + 8.dp + 20.dp + col.paddingBottom
                (scroll.height - used).coerceAtLeast(320.dp)
            } else (88 + 80 + 60 + 64 + 30).dp
            if (abs(it.height - want) > 2) {
                it.height = want
                root.post { flipCard.layoutParams = it }
            }
        }
    }

    private fun commentNote(text: String, retry: Boolean = false) {
        commentList.addView(label(text, 15f, Colors.DIM).apply {
            gravity = Gravity.CENTER
            setPadding(8.dp, 24.dp, 8.dp, 24.dp)
            tag = "note"
            if (retry) setOnClickListener { loadComments(commentsNext == null && commentList.childCount <= 1) }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun clearNotes() {
        for (i in commentList.childCount - 1 downTo 0) if (commentList.getChildAt(i).tag == "note") commentList.removeViewAt(i)
    }

    private fun loadComments(reset: Boolean) {
        val id = videoId ?: return
        if (commentsLoading && !reset) return
        if (reset) {
            commentsFor = id
            commentsNext = null
            commentList.removeAllViews()
            commentCount.text = ""
            commentScroll.scrollTo(0, 0)
        }
        val page = commentsNext
        if (!reset && page == null) return
        commentsLoading = true
        clearNotes()
        commentNote("Loading comments…")
        io.execute {
            try {
                val p = if (reset || page == null) Comments.first(id) else Comments.more(id, page)
                ui.post {
                    if (commentsFor != id) return@post
                    commentsLoading = false
                    clearNotes()
                    if (reset) {
                        commentCount.text = if (p.total > 0) "%,d".format(p.total) else ""
                        if (p.disabled) { commentNote("Comments are turned off for this video."); return@post }
                        if (p.items.isEmpty()) { commentNote("No comments yet."); return@post }
                    }
                    p.items.forEach { commentList.addView(commentRow(it, id, false)) }
                    commentsNext = p.next
                }
            } catch (e: Throwable) {
                ui.post {
                    if (commentsFor != id) return@post
                    commentsLoading = false
                    clearNotes()
                    commentNote("Couldn't load comments. Tap to try again.", retry = true)
                }
            }
        }
    }

    /** Comment text with its timestamps turned into gold links that jump the player there. */
    private fun commentText(html: String): CharSequence {
        val sb = android.text.SpannableStringBuilder(
            android.text.Html.fromHtml(html.replace("\n", "<br>"), android.text.Html.FROM_HTML_MODE_LEGACY)
        )
        // YouTube's own links: keep timestamp ones (as our jump links), drop the rest
        sb.getSpans(0, sb.length, android.text.style.URLSpan::class.java).forEach { sb.removeSpan(it) }
        TIME_RE.findAll(sb).forEach { m ->
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val secs = h * 3600 + m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt()
            val t = secs.toFloat()
            sb.setSpan(object : android.text.style.ClickableSpan() {
                override fun onClick(w: View) {
                    if (dur > 0f && t > dur) { toast("That time is past the end of the song"); return }
                    w.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    userSeek(t)
                    if (!playing) togglePlay()
                    toast("Jumped to ${fmt(t, false)}")
                }
                override fun updateDrawState(ds: android.text.TextPaint) {
                    ds.color = Colors.MARK
                    ds.isFakeBoldText = true
                    ds.isUnderlineText = false
                }
            }, m.range.first, m.range.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        sb.setSpan(KeepFontSpan(), 0, sb.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return sb
    }

    private fun commentRow(c: Comment, id: String, isReply: Boolean): View {
        val avatar = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Colors.KEY) }
            clipToOutline = true
        }
        c.avatar?.let { loadThumb(it, avatar) }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (c.pinned) body.addView(label("Pinned", 12f, Colors.DIM))
        body.addView(label(keepFont(listOf(c.author, c.ago).filter { it.isNotBlank() }.joinToString("  ·  ")), 13f, Colors.DIM).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        body.addView(label("", 15f).apply {
            text = commentText(c.html)
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
            highlightColor = 0x33D9BC6A
            setLineSpacing(0f, 1.1f)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 3.dp })
        val foot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (c.likes.isNotBlank()) foot.addView(label("\u25B2 ${c.likes}", 13f, Colors.DIM))
        if (c.hearted) foot.addView(label("\u2665 by creator", 13f, Colors.RED), LinearLayout.LayoutParams(-2, -2).apply { marginStart = 12.dp })
        val repliesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (!isReply && c.replyCount > 0 && c.replies != null) {
            val more = label("${c.replyCount} ${if (c.replyCount == 1) "reply" else "replies"}", 13f, Colors.MARK, bold = true)
            more.setPadding(0, 6.dp, 12.dp, 6.dp)
            more.setOnClickListener {
                if (repliesBox.childCount > 0) { repliesBox.removeAllViews(); return@setOnClickListener }
                repliesBox.addView(label("Loading replies…", 13f, Colors.DIM))
                val pg = c.replies
                io.execute {
                    try {
                        val p = Comments.more(id, pg)
                        ui.post {
                            repliesBox.removeAllViews()
                            p.items.forEach { repliesBox.addView(commentRow(it, id, true)) }
                        }
                    } catch (e: Throwable) {
                        ui.post { repliesBox.removeAllViews(); repliesBox.addView(label("Couldn't load replies", 13f, Colors.DIM)) }
                    }
                }
            }
            foot.addView(more, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 16.dp })
        }
        body.addView(foot, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4.dp })
        body.addView(repliesBox)
        val size = if (isReply) 26 else 34
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(if (isReply) 4.dp else 0, 12.dp, 0, 0)
            addView(avatar, LinearLayout.LayoutParams(size.dp, size.dp))
            addView(body, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 10.dp })
        }
    }

    private var titleOpen = false
    private val closeTitle = Runnable { if (titleOpen) toggleTitle() }

    /** Tap the song name: show it in full (the buttons beside it step aside), tap again or wait to go back. */
    private fun toggleTitle() {
        titleOpen = !titleOpen
        // buttons slide off to the right (and back in) while the title smoothly takes the space
        val slide = android.transition.TransitionSet()
            .addTransition(android.transition.Slide(Gravity.END).apply {
                addTarget(plBtn); addTarget(dlBtn); addTarget(heartBtn)
            })
            .addTransition(android.transition.Fade().apply { addTarget(plBtn); addTarget(dlBtn); addTarget(heartBtn) })
            .addTransition(android.transition.ChangeBounds())
            .setDuration(280)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
        android.transition.TransitionManager.beginDelayedTransition(titleRow.parent as? ViewGroup ?: titleRow, slide)
        val side = if (titleOpen) View.GONE else View.VISIBLE
        plBtn.visibility = side; dlBtn.visibility = side; heartBtn.visibility = side
        nowText.apply {
            if (titleOpen) {
                isSingleLine = false
                maxLines = if (landscape) 2 else 6
                ellipsize = TextUtils.TruncateAt.END
                isHorizontalFadingEdgeEnabled = false
            } else {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.MARQUEE
                isHorizontalFadingEdgeEnabled = true
                isSelected = true
            }
        }
        ui.removeCallbacks(closeTitle)
        if (titleOpen) ui.postDelayed(closeTitle, 6000)
    }

    private fun abLabel(letter: String, t: Float?): CharSequence {
        val sub = t?.let { fmt(it, true) } ?: "tap to set"
        val sp = android.text.SpannableString(if (landscape) "$letter  $sub" else "$letter\n$sub")
        sp.setSpan(android.text.style.RelativeSizeSpan(if (landscape) 1.3f else 1.5f), 0, letter.length, 0)
        sp.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, letter.length, 0)
        sp.setSpan(SansSpan(), 0, letter.length, 0)   // the A / B letter in sans-serif
        val from = if (landscape) letter.length + 2 else letter.length + 1
        if (landscape) sp.setSpan(CenteredSmallSpan(0.75f, 1.3f), from, sp.length, 0)
        else sp.setSpan(android.text.style.RelativeSizeSpan(0.6f), from, sp.length, 0)
        sp.setSpan(android.text.style.StyleSpan(Typeface.NORMAL), from, sp.length, 0)
        return sp
    }

    /** "1:23.4", "83.4" or "1:02:03.5" -> seconds */
    private fun parseTime(raw: String): Float? {
        val t = raw.trim().replace(',', '.')
        if (t.isEmpty()) return null
        val parts = t.split(':')
        if (parts.size > 3) return null
        var sec = 0.0
        for (p in parts) {
            val v = p.toDoubleOrNull() ?: return null
            if (v < 0) return null
            sec = sec * 60 + v
        }
        return sec.toFloat()
    }

    private fun typeTime(isA: Boolean) {
        if (!ready()) return
        setABtn.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val start = (if (isA) a else b) ?: now()
        val input = EditText(this).apply {
            typeface = Fonts.regular
            setText(fmt(start, true))
            selectAll()
            typeface = Typeface.DEFAULT   // a time: numbers stay sans-serif
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            gravity = Gravity.CENTER
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_DATETIME or android.text.InputType.TYPE_DATETIME_VARIATION_NORMAL
            setPadding(20.dp, 20.dp, 20.dp, 20.dp)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 8.dp, 20.dp, 0)
            addView(input)
            addView(label("Like 1:23.4  ·  or seconds: 83.4", 14f, Colors.DIM).apply { gravity = Gravity.CENTER })
        }
        val d = dialog()
            .setTitle(if (isA) "Set A to an exact time" else "Set B to an exact time")
            .setView(box)
            .setPositiveButton("Set", null)
            .setNegativeButton("Cancel", null)
            .create()
        d.setOnShowListener {
            input.requestFocus()
            d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val t = parseTime(input.text.toString())
                val max = if (dur > 0f) dur else Float.MAX_VALUE
                when {
                    t == null -> toast("Type a time like 1:23.4")
                    t > max -> toast("The song is only ${fmt(dur, false)} long")
                    isA -> {
                        a = t
                        b?.let { if (it <= t) b = null }
                        loopOn = loopOn && b != null
                        seek(t)
                        refresh(); d.dismiss()
                    }
                    else -> {
                        val aa = a
                        if (aa != null && t <= aa) { toast("B has to be after A (${fmt(aa, true)})"); return@setOnClickListener }
                        b = t
                        if (aa != null) { loopOn = true; seek(maxOf(aa, t - 2f)) }
                        refresh(); d.dismiss()
                    }
                }
            }
        }
        d.show()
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

    /** Hold a chapter on the seek bar to loop that whole chapter. */
    private fun loopChapter(i: Int) {
        if (videoId == null || i !in chapters.indices) return
        val start = chapters[i].start
        val end = if (i + 1 < chapters.size) chapters[i + 1].start else dur
        if (end <= start) return
        val switching = loopOn && playing
        a = start
        b = end
        loopOn = true
        seek(start)
        if (!playing) togglePlay()
        refresh()
        if (switching) loopGlow.replay()
        toast("Looping: ${chapters[i].title.ifBlank { "chapter ${i + 1}" }}")
    }

    private fun saveLoop() {
        val id = videoId
        val aa = a
        val bb = b
        if (id == null || aa == null || bb == null) { toast("Set A and B first"); return }
        val chapterName = chapterFor(aa, bb)?.title ?: ""
        saved.add(0, SavedLoop(id, title, aa, bb, chapterName))
        store.save(saved)
        val wasFav = favs.any { it.id == id }
        addSong(id, title)
        renderFavs()
        refresh()
        toast(if (wasFav) "Loop saved under this song" else "Loop saved · song added to My songs")
    }

    private fun refresh() {
        if (loopOn && songLoop) songLoop = false
        if (::cardBack.isInitialized && showingComments && commentsFor != videoId) loadComments(true)   // starting an A-B loop (chip, chapter...) ends whole-song repeat
        playBtn.icon(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        coverPlayIcon.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        refreshMiniBar()
        loopGlow.active = loopOn && playing
        // paused: keep the cover icons showing; playing: let them fade after a moment
        if (!playing && !coverIconsShown) showCoverIcons()
        else if (playing && coverIconsShown) scheduleHideCoverIcons()
        loopBtn.icon(when {
            songLoop -> R.drawable.ic_repeat_one     // loop arrows with a "1": the whole song
            loopOn -> R.drawable.ic_loop_ab          // loop arrows with "AB": looping A to B
            else -> R.drawable.ic_loop_off
        })
        // Loop on = gold
        loopBtn.bg(if (loopOn || songLoop) Colors.MARK else Colors.KEY)
        loopBtn.tint(if (loopOn || songLoop) Colors.MARK_INK else Colors.INK)
        setABtn.text = abLabel("A", a)
        setBBtn.text = abLabel("B", b)
        // A/B: grey until set, white once set, gold while the loop is on
        fun abColor(set: Boolean) = when {
            !set -> Colors.KEY to Colors.INK
            loopOn -> Colors.MARK to Colors.MARK_INK
            else -> Colors.SET to Colors.ACC_INK
        }
        abColor(a != null).let { (bg, ink) -> setABtn.recolor(bg, ink) }
        abColor(b != null).let { (bg, ink) -> setBBtn.recolor(bg, ink) }
        abText.text = if (a == null && b == null) "" else "A ${a?.let { fmt(it, true) } ?: "–"}  B ${b?.let { fmt(it, true) } ?: "–"}"
        durText.text = if (dur > 0) fmt(dur, false) else ""
        // only reset the text when it changes, so the ticker doesn't restart on every update
        if (nowText.tag != title) {
            nowText.tag = title
            nowText.text = keepFont(title)
            nowText.isSelected = true
        }
        nowAnim?.let { if (playing) it.resume() else it.pause() }
        val aa0 = a
        val bb0 = b
        val isSaved = videoId != null && aa0 != null && bb0 != null &&
            saved.any { it.id == videoId && abs(it.a - aa0) < 0.05f && abs(it.b - bb0) < 0.05f }
        saveBtn.bg(if (isSaved) Colors.MARK else Colors.KEY)
        saveBtn.tint(if (isSaved) Colors.MARK_INK else Colors.INK)
        saveBtn.txt.setTextColor(if (isSaved) Colors.MARK_INK else Colors.INK)
        saveBtn.text(if (isSaved) "Saved" else "Save")
        if (landscape) saveBtn.txt.visibility = View.GONE
        renderLoopChips()
        val vid = videoId
        if (vid != null && vid == downloadingId) {
            dlBtn.img.visibility = View.GONE
            dlBtn.text("$dlPct%")
            dlBtn.txt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            (dlBtn.txt.layoutParams as LinearLayout.LayoutParams).marginStart = 0
        } else {
            val isOff = vid != null && offline.has(vid)
            dlBtn.text(null)
            dlBtn.icon(if (isOff) R.drawable.ic_download_done else R.drawable.ic_download)
            dlBtn.tint(Colors.INK)
        }
        pushMedia()
        val ri = recent.indexOfFirst { it.id == videoId && it.title.isBlank() }
        if (ri >= 0 && title.isNotBlank()) {
            recent[ri] = recent[ri].copy(title = title)
            store.saveRecent(recent)
            renderRecent()
        }
        // fill in a song's name if it was added before the name loaded
        val fi = favs.indexOfFirst { it.id == videoId && it.title.isBlank() }
        if (fi >= 0 && title.isNotBlank()) {
            favs[fi] = favs[fi].copy(title = title)
            store.saveFavorites(favs)
            renderFavs()
        }
        val isFav = videoId != null && favs.any { it.id == videoId }
        heartBtn.icon(if (isFav) R.drawable.ic_heart else R.drawable.ic_heart_border)
        heartBtn.tint(Colors.INK)
        bar.duration = dur
        bar.chapters = chapters
        bar.a = a
        bar.b = b
        bar.looping = loopOn
        bar.invalidate()
    }

    private var confirmId: String? = null
    private var expandedId: String? = null
    private var confirmAt = 0L

    /** Removing a song that has loops needs a second tap, so loops aren't lost by a splash. */
    private fun removeSong(id: String) {
        val n = saved.count { it.id == id }
        val now = SystemClock.elapsedRealtime()
        if (n > 0 && (confirmId != id || now - confirmAt > 4000)) {
            confirmId = id
            confirmAt = now
            toast("Tap again to remove this song and its $n loop${if (n == 1) "" else "s"}")
            return
        }
        confirmId = null
        favs.removeAll { it.id == id }
        playlists.forEach { it.ids.remove(id) }
        store.savePlaylists(playlists)
        saved.removeAll { it.id == id }
        store.saveFavorites(favs)
        store.save(saved)
        renderFavs()
        refresh()
        toast("Removed from My songs")
    }

    private fun addSong(id: String, t: String) {
        if (favs.any { it.id == id }) return
        favs.add(0, Favorite(id, t))
        store.saveFavorites(favs)
    }

    private fun toggleFav() {
        val id = videoId ?: run { toast("Pick a song first"); return }
        if (favs.any { it.id == id }) { removeSong(id); return }
        addSong(id, title)
        toast("Added to My songs")
        renderFavs()
        refresh()
    }

    // ---------- organizing My songs ----------

    private fun buildFavSection(): LinearLayout {
        sortBtn = key("", Colors.KEY, 48, 15f) { cycleSort() }.apply { setPadding(16.dp, 0, 16.dp, 0) }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("My songs", 20f, bold = true).apply { typeface = Fonts.serifBold }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(sortBtn, LinearLayout.LayoutParams(-2, 48.dp))
        }
        val search = EditText(this).apply {
            typeface = Fonts.regular
            hint = "Search my songs"
            leadIcon(R.drawable.ic_search, Colors.DIM, 22)
            setHintTextColor(Colors.DIM)
            setTextColor(Colors.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            background = bgShape(Colors.PANEL)
            setPadding(16.dp, 0, 16.dp, 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) {
                    favQuery = e?.toString() ?: ""
                    renderFavs()
                }
            })
            setOnEditorActionListener { v, _, _ ->
                getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus(); true
            }
        }
        favChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(favChips, FrameLayout.LayoutParams(-2, -1))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, LinearLayout.LayoutParams(-1, 48.dp))
            addView(search, LinearLayout.LayoutParams(-1, 52.dp).apply { topMargin = 10.dp })
            addView(chipScroll, LinearLayout.LayoutParams(-1, 48.dp).apply { topMargin = 10.dp })
            addView(favList, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12.dp })
            // backup: save everything to a file, or bring it back
            addView(label("Backup", 18f, bold = true).apply { typeface = Fonts.serifBold }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 28.dp })
            addView(label("Songs, loops and playlists. Offline audio isn't included.", 15f, Colors.DIM).apply { typeface = Fonts.serif },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4.dp })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(iconKey(R.drawable.ic_export, iconDp = 26, text = "Export") { exportBackup() }, LinearLayout.LayoutParams(0, -1, 1f))
                addView(iconKey(R.drawable.ic_download, iconDp = 26, text = "Import") { importBackup() },
                    LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = 10.dp })
            }, LinearLayout.LayoutParams(-1, 60.dp).apply { topMargin = 10.dp })
        }
    }

    private val sortNames = linkedMapOf(
        "added" to "Recently added", "played" to "Recently played", "plays" to "Most played", "az" to "A–Z"
    )

    private fun cycleSort() {
        val keys = sortNames.keys.toList()
        favSort = keys[(keys.indexOf(favSort) + 1) % keys.size]
        store.putString("favSort", favSort)
        renderFavs()
    }

    private fun renderFavChips() {
        sortBtn.text = "⇅ " + (sortNames[favSort] ?: "Sort")
        favChips.removeAllViews()
        if (favFilter.startsWith("pl:") && playlists.none { "pl:${it.name}" == favFilter }) favFilter = "all"
        val chips = mutableListOf("all" to "All", "loops" to "With loops", "offline" to "✓ Offline")
        playlists.forEach { chips.add("pl:${it.name}" to it.name) }
        chips.forEachIndexed { i, (k, text) ->
            val active = favFilter == k
            val chip = key(if (k.startsWith("pl:")) keepFont("☰ $text") else text, if (active) Colors.ACC else Colors.KEY, 48, 16f) {
                favFilter = k
                store.putString("favFilter", k)
                renderFavs()
            }.apply {
                setPadding(18.dp, 0, 18.dp, 0)
                if (active) setTextColor(Colors.ACC_INK)
            }
            if (k.startsWith("pl:")) chip.setOnLongClickListener { playlistOptions(k.removePrefix("pl:")); true }
            favChips.addView(chip, LinearLayout.LayoutParams(-2, -1).apply { if (i > 0) marginStart = 8.dp })
        }
        favChips.addView(key("+ Playlist", Colors.PANEL, 48, 16f) { newPlaylist(null) }.apply {
            setPadding(18.dp, 0, 18.dp, 0)
        }, LinearLayout.LayoutParams(-2, -1).apply { marginStart = 8.dp })
    }

    private fun visibleSongs(): List<Favorite> {
        var list: List<Favorite> = favs
        val pl = if (favFilter.startsWith("pl:")) playlists.firstOrNull { "pl:${it.name}" == favFilter } else null
        list = when {
            favFilter == "loops" -> list.filter { f -> saved.any { it.id == f.id } }
            favFilter == "offline" -> list.filter { offline.has(it.id) }
            pl != null -> pl.ids.asReversed().mapNotNull { id -> favs.firstOrNull { it.id == id } }
            else -> list
        }
        val q = favQuery.trim()
        if (q.isNotEmpty()) list = list.filter { it.title.contains(q, ignoreCase = true) }
        list = when (favSort) {
            "played" -> list.sortedByDescending { stats[it.id]?.get(1) ?: 0L }
            "plays" -> list.sortedByDescending { stats[it.id]?.get(0) ?: 0L }
            "az" -> list.sortedBy { it.title.lowercase() }
            else -> list // newest first
        }
        // the song that's playing goes to the top
        return list.sortedByDescending { it.id == videoId }
    }

    private fun dialog() = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    /** Tick which playlists a song belongs to. */
    private fun pickPlaylists(id: String, t: String) {
        if (playlists.isEmpty()) {
            newPlaylist(id to t)
            return
        }
        val names = playlists.map { it.name }.toTypedArray()
        val checked = playlists.map { id in it.ids }.toBooleanArray()
        dialog()
            .setTitle("Add to playlists")
            .setMultiChoiceItems(names, checked) { _, which, on -> checked[which] = on }
            .setPositiveButton("Done") { _, _ ->
                playlists.forEachIndexed { i, p ->
                    if (checked[i] && id !in p.ids) p.ids.add(id)
                    if (!checked[i]) p.ids.remove(id)
                }
                if (checked.any { it }) addSong(id, t)
                store.savePlaylists(playlists)
                renderFavs(); refresh()
            }
            .setNeutralButton("New playlist") { _, _ -> newPlaylist(id to t) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Make a playlist; if a song is given, put it in. */
    private fun newPlaylist(song: Pair<String, String>?) {
        val input = EditText(this).apply {
            typeface = Fonts.regular
            hint = "Playlist name"
            isSingleLine = true
            setPadding(20.dp, 16.dp, 20.dp, 16.dp)
        }
        dialog()
            .setTitle("New playlist")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val p = playlists.firstOrNull { it.name.equals(name, true) } ?: Playlist(name, mutableListOf()).also { playlists.add(it) }
                song?.let { (id, t) -> if (id !in p.ids) p.ids.add(id); addSong(id, t) }
                store.savePlaylists(playlists)
                favFilter = "pl:${p.name}"
                store.putString("favFilter", favFilter)
                renderFavs(); refresh()
                toast(if (song != null) "Added to ${p.name}" else "Playlist ${p.name} created")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Hold a playlist chip: rename or delete it. */
    private fun playlistOptions(name: String) {
        val p = playlists.firstOrNull { it.name == name } ?: return
        dialog()
            .setTitle(name)
            .setItems(arrayOf("Rename", "Delete playlist (songs stay in My songs)")) { _, which ->
                if (which == 0) {
                    val input = EditText(this).apply {
            typeface = Fonts.regular
                        setText(p.name); isSingleLine = true
                        setPadding(20.dp, 16.dp, 20.dp, 16.dp)
                    }
                    dialog().setTitle("Rename playlist").setView(input)
                        .setPositiveButton("Save") { _, _ ->
                            val n = input.text.toString().trim()
                            if (n.isNotEmpty()) {
                                if (favFilter == "pl:${p.name}") favFilter = "pl:$n"
                                p.name = n
                                store.savePlaylists(playlists); store.putString("favFilter", favFilter)
                                renderFavs()
                            }
                        }
                        .setNegativeButton("Cancel", null).show()
                } else {
                    playlists.remove(p)
                    if (favFilter == "pl:$name") favFilter = "all"
                    store.savePlaylists(playlists); store.putString("favFilter", favFilter)
                    renderFavs()
                    toast("Playlist deleted")
                }
            }
            .show()
    }

    /** My songs: each song, with its saved loops listed under it. */
    private fun renderFavs() {
        renderLoopChips()
        favList.removeAllViews()
        renderFavChips()
        if (favs.isEmpty()) {
            favList.addView(label("Tap ♡ next to a song, or save a loop, to add it here.", 16f, Colors.DIM))
            return
        }
        val shown = visibleSongs()
        if (shown.isEmpty()) {
            favList.addView(label(
                when {
                    favQuery.isNotBlank() -> "No songs match \"$favQuery\"."
                    favFilter.startsWith("pl:") -> "No songs in this playlist yet. Tap ☰+ on a playing song, or hold any song in All."
                    favFilter == "loops" -> "No songs with saved loops yet."
                    favFilter == "offline" -> "No offline songs yet. Tap ⬇ on a playing song."
                    else -> "Nothing here."
                }, 16f, Colors.DIM
            ))
            return
        }
        shown.forEachIndexed { i, f ->
            val loops = saved.filter { it.id == f.id }.sortedWith(compareBy({ it.a }, { it.b }))
            val playing = f.id == videoId
            val expanded = loops.isNotEmpty() && expandedId == f.id
            val name = f.title.ifBlank { f.id }
            val loopText = when {
                loops.isEmpty() -> null
                expanded -> "▾  Tap again to play whole song"
                else -> "▸  ${loops.size} loop${if (loops.size == 1) "" else "s"}"
            }
            val sub = listOfNotNull(loopText, if (offline.has(f.id)) "✓ Offline" else null)
                .joinToString("   ").ifBlank { null }
            val card = songCard(keepFont(name), sub, playing, thumbId = f.id) {
                // songs with loops: first tap shows the loops, next tap plays from the start
                if (loops.isNotEmpty() && expandedId != f.id) {
                    expandedId = f.id
                    renderFavs()
                } else {
                    load(f.id, f.title)
                }
            }
            card.setOnLongClickListener { pickPlaylists(f.id, f.title); true }
            val del = key("✕", Colors.DANGER, 64, 22f) { removeSong(f.id) }
            favList.add(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(card, LinearLayout.LayoutParams(0, -2, 1f))
                // match the card's height exactly
                addView(del, LinearLayout.LayoutParams(72.dp, -1).apply { marginStart = 8.dp })
            }, top = if (i == 0) 0 else 14)

            if (expanded) loops.forEachIndexed { j, l ->
                // a real card (not a button) so long chapter names wrap with even padding
                val play = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = 60.dp
                    setPadding(16.dp, 12.dp, 16.dp, 12.dp)
                    background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), bgShape(Colors.MARK_DARK), null)
                    isClickable = true
                    setOnClickListener { v ->
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        load(l.id, l.title.ifBlank { f.title }, l.a, l.b)
                    }
                    setOnLongClickListener { v ->
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        showLoopActions(v, { renameLoop(l) }, { updateLoop(l) }, { deleteLoop(l) })
                        true
                    }
                    addView(label(loopLabel(l), 18f, bold = true).apply {
                        leadIcon(R.drawable.ic_loop_on, Colors.INK, 22)   // same colour as the text
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                    })
                }
                val x = key("✕", Colors.DANGER, 60, 20f) {
                    saved.remove(l)
                    store.save(saved)
                    renderFavs()
                    toast("Loop deleted")
                }
                favList.add(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(28.dp, 0, 0, 0)
                    addView(play, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(x, LinearLayout.LayoutParams(64.dp, -1).apply { marginStart = 8.dp })
                }, top = 8)
            }
        }
    }

    private fun renderSaved() = renderFavs()

    private fun renderRecent() {
        recentList.removeAllViews()
        // skip the song that's playing now; it's already on screen
        val list = recent.filter { it.id != videoId }.take(8)
        list.forEachIndexed { i, r ->
            val card = songCard(keepFont(r.title.ifBlank { r.id }), null, false, thumbId = r.id) { load(r.id, r.title) }
            recentList.add(card, top = if (i == 0) 0 else 10)
        }
        recentSection.visibility = if (list.isEmpty() || showingComments) View.GONE else View.VISIBLE
    }

    /** Small floating red trash button above a view. */
    /** Floating round buttons above a loop: pencil (rename), gold arrows (update to current A–B), red trash (delete). */
    private fun showLoopActions(anchor: View, onRename: () -> Unit, onUpdate: () -> Unit, onDelete: () -> Unit) {
        val size = 64.dp
        val gap = 14.dp
        lateinit var pw: android.widget.PopupWindow
        fun round(color: Int, icon: Int, tint: Int = Colors.INK, click: () -> Unit) = FrameLayout(this).apply {
            background = RippleDrawable(
                ColorStateList.valueOf(0x55FFFFFF),
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) },
                null
            )
            elevation = 8.dp.toFloat()
            isClickable = true
            setOnClickListener { pw.dismiss(); click() }
            addView(ImageView(this@MainActivity).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(tint) },
                FrameLayout.LayoutParams(32.dp, 32.dp, Gravity.CENTER))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(8.dp, 8.dp, 8.dp, 8.dp)
            addView(round(Colors.CARD_ON, R.drawable.ic_edit, click = onRename), LinearLayout.LayoutParams(size, size))
            addView(round(Colors.MARK, R.drawable.ic_sync, Colors.MARK_INK, onUpdate), LinearLayout.LayoutParams(size, size).apply { marginStart = gap })
            addView(round(Colors.RED, R.drawable.ic_trash, click = onDelete), LinearLayout.LayoutParams(size, size).apply { marginStart = gap })
        }
        val w = size * 3 + gap * 2 + 16.dp
        val h = size + 16.dp
        pw = android.widget.PopupWindow(box, w, h, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            elevation = 8.dp.toFloat()
        }
        pw.showAsDropDown(anchor, (anchor.width - w) / 2, -(anchor.height + h))
        ui.postDelayed({ if (pw.isShowing) pw.dismiss() }, 6000)
    }

    /** Give a saved loop your own name (empty = show its times again). */
    private fun renameLoop(l: SavedLoop) {
        val input = EditText(this).apply {
            typeface = Fonts.regular
            setText(l.name)
            hint = "${fmt(l.a, true)} – ${fmt(l.b, true)}"
            selectAll()
            isSingleLine = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(20.dp, 18.dp, 20.dp, 18.dp)
        }
        val d = dialog()
            .setTitle("Rename loop")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val i = saved.indexOf(l)
                if (i >= 0) {
                    saved[i] = l.copy(name = input.text.toString().trim())
                    store.save(saved)
                    renderFavs(); refresh()
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        d.setOnShowListener {
            input.requestFocus()
            d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        d.show()
    }

    /** Overwrite a saved loop with the A and B you have set now (keeps its name). */
    private fun updateLoop(l: SavedLoop) {
        val aa = a
        val bb = b
        when {
            videoId != l.id -> toast("Play this loop's song to update it")
            aa == null || bb == null -> toast("Set A and B first")
            else -> {
                val i = saved.indexOf(l)
                if (i < 0) return
                saved[i] = l.copy(a = aa, b = bb)
                store.save(saved)
                renderFavs(); refresh()
                toast("Loop updated to ${fmt(aa, true)} – ${fmt(bb, true)}")
            }
        }
    }

    private fun deleteLoop(l: SavedLoop) {
        saved.remove(l)
        store.save(saved)
        renderFavs()
        refresh()
        toast("Loop deleted")
    }

    private var bubble: android.widget.PopupWindow? = null
    private var bubbleText: TextView? = null

    /** Bubble above the seek bar while sliding: chapter name and time under your finger. */
    private fun scrubBubble(t: Float?, x: Float) {
        if (t == null) { bubble?.dismiss(); return }
        val ch = chapters.lastOrNull { it.start <= t }?.title?.takeIf { chapters.size > 1 && it.isNotBlank() }
        val tv = bubbleText ?: label("", 16f, Colors.ACC_INK, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            maxWidth = 260.dp
            ellipsize = TextUtils.TruncateAt.END
            background = bgShape(Colors.ACC, 14)
            setPadding(16.dp, 10.dp, 16.dp, 10.dp)
        }.also { bubbleText = it }
        tv.text = if (ch != null) android.text.SpannableStringBuilder(keepFont(ch)).append("\n").append(fmt(t, false)) else fmt(t, false)
        tv.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = tv.measuredWidth
        val h = tv.measuredHeight
        val loc = IntArray(2)
        bar.getLocationInWindow(loc)
        val screenW = root.width
        val px = (loc[0] + x - w / 2f).toInt().coerceIn(8.dp, (screenW - w - 8.dp).coerceAtLeast(8.dp))
        val py = loc[1] - h - 10.dp
        val pw = bubble ?: android.widget.PopupWindow(tv, -2, -2, false).apply {
            isTouchable = false
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            elevation = 6.dp.toFloat()
        }.also { bubble = it }
        if (pw.isShowing) pw.update(px, py, w, h) else pw.showAtLocation(root, Gravity.NO_GRAVITY, px, py)
    }

    private fun loopLabel(l: SavedLoop): CharSequence =
        if (l.name.isNotBlank()) keepFont(l.name) else "${fmt(l.a, true)} – ${fmt(l.b, true)}"

    /** The chapter that exactly matches A to B, if any. */
    private fun chapterFor(aa: Float, bb: Float): Chapter? = chapters.indices.firstOrNull { i ->
        val end = if (i + 1 < chapters.size) chapters[i + 1].start else dur
        abs(chapters[i].start - aa) < 0.15f && abs(end - bb) < 0.15f
    }?.let { chapters[it] }

    /** Chips for the playing song's saved loops. Tap one to loop it right away. */
    private fun renderLoopChips() {
        val id = videoId
        val loops = if (id == null) emptyList() else saved.filter { it.id == id }.sortedWith(compareBy({ it.a }, { it.b }))
        val k = "$id|${loops.joinToString { "${it.a}-${it.b}-${it.name}" }}|$a|$b|$loopOn|${chapters.size}"
        if (k == chipKey) return
        chipKey = k
        loopChips.removeAllViews()
        val hasChapters = chapters.size > 1
        // always shown once a song is loaded: chapters + loops, or a hint box when there are no loops
        loopStrip.visibility = if (id == null || showingComments) View.GONE else View.VISIBLE
        if (hasChapters) {
            loopChips.addView(key("Chapters", Colors.KEY, 48, 17f) { openChapters() }.apply {
                leadIcon(R.drawable.ic_chapters, Colors.INK, 22)
                setPadding(18.dp, 0, 18.dp, 0)
            }, LinearLayout.LayoutParams(-2, -1))
        }
        if (loops.isEmpty() && id != null) {
            val hint = label("Saved Loops Will Appear Here", 15f, Colors.MARK).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(16.dp, 0, 16.dp, 0)
                background = GradientDrawable().apply {
                    cornerRadius = 18.dp.toFloat()
                    setStroke(2.dp, Colors.MARK, 8.dp.toFloat(), 6.dp.toFloat())   // dashed gold outline
                }
                minWidth = 200.dp
            }
            loopChips.addView(hint, LinearLayout.LayoutParams(0, -1, 1f).apply { if (hasChapters) marginStart = 10.dp })
        }
        loops.forEachIndexed { i, l ->
            val active = loopOn && a == l.a && b == l.b
            lateinit var chipRef: View
            val chip = key(loopLabel(l), if (active) Colors.MARK else Colors.MARK_DARK, 48, 17f) {
                chipRef.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                val switching = loopOn && playing
                a = l.a
                b = l.b
                loopOn = true
                seek(l.a)
                if (!playing) togglePlay()
                refresh()
                if (switching) loopGlow.replay()
            }.apply {
                setPadding(18.dp, 0, 18.dp, 0)
                if (active) setTextColor(Colors.MARK_INK)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = 280.dp
                leadIcon(R.drawable.ic_loop_on, if (active) Colors.MARK_INK else Colors.INK, 20)   // same colour as the text
            }
            chipRef = chip
            // hold a loop: pencil (rename) and trash (delete) pop up above it
            chip.setOnLongClickListener {
                chip.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                showLoopActions(chip, { renameLoop(l) }, { updateLoop(l) }, { deleteLoop(l) })
                true
            }
            loopChips.addView(chip, LinearLayout.LayoutParams(-2, -1).apply { if (i > 0 || hasChapters) marginStart = 10.dp })
        }
    }

    /** A song tile: name (up to 2 lines) with an optional small line under it, evenly padded. */
    private var nowAnim: android.animation.ObjectAnimator? = null

    private val thumbCache = android.util.LruCache<String, android.graphics.Bitmap>(80)

    /** Small cover image for a song: from the offline copy if saved, otherwise from YouTube. */
    private fun thumbInto(id: String, iv: ImageView) {
        iv.tag = id
        thumbCache.get(id)?.let { iv.setImageBitmap(it); return }
        io.execute {
            try {
                val off = offline.get(id)
                val bmp = off?.thumb?.let { BitmapFactory.decodeFile(it.path) } ?: run {
                    val req = okhttp3.Request.Builder().url("https://i.ytimg.com/vi/$id/mqdefault.jpg").build()
                    http.newCall(req).execute().use { r -> r.body?.byteStream()?.let { BitmapFactory.decodeStream(it) } }
                }
                if (bmp != null) {
                    // keep covers small in memory
                    val small = if (bmp.width > 480) android.graphics.Bitmap.createScaledBitmap(bmp, 480, bmp.height * 480 / bmp.width, true) else bmp
                    thumbCache.put(id, small)
                    ui.post { if (iv.tag == id) iv.setImageBitmap(small) }
                }
            } catch (e: Exception) { }
        }
    }

    /** Song card with its cover on the left, fading smoothly into the card colour. */
    private fun songCard(title: CharSequence, sub: String?, active: Boolean, thumbId: String?, click: () -> Unit): View {
        if (thumbId == null) return songCard(title, sub, active, click)
        val base = if (active) Colors.CARD_ON else Colors.KEY
        val card = FrameLayout(this).apply {
            background = bgShape(base, 18)
            clipToOutline = true
            minimumHeight = 80.dp
            foreground = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), null, bgShape(0xFFFFFFFF.toInt(), 18))
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }
        // the cover never sets the card's height (big offline covers made giant cards)
        val img = object : ImageView(this) {
            override fun onMeasure(w: Int, h: Int) {
                if (View.MeasureSpec.getMode(h) == View.MeasureSpec.EXACTLY) super.onMeasure(w, h)
                else setMeasuredDimension(View.MeasureSpec.getSize(w), 0)
            }
        }.apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        // the cover sits in its own box so the zoom stays inside it (no strip past the fade)
        val imgBox = FrameLayout(this).apply { clipChildren = true; clipToPadding = true }
        imgBox.addView(img, FrameLayout.LayoutParams(-1, -1))
        card.addView(imgBox, FrameLayout.LayoutParams(160.dp, -1, Gravity.START))
        thumbInto(thumbId, img)
        if (active) {
            // playing: the cover slowly breathes in and out
            nowAnim?.cancel()
            nowAnim = android.animation.ObjectAnimator.ofPropertyValuesHolder(
                img,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.12f),
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.12f)
            ).apply {
                duration = 3500
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                start()
                if (!playing) pause()
            }
        }
        val rgb = base and 0x00FFFFFF
        val fade = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x14000000 or rgb, 0x66000000 or rgb, 0xD9000000.toInt() or rgb, 0xFF000000.toInt() or rgb)
            )
        }
        card.addView(fade, FrameLayout.LayoutParams(160.dp, -1, Gravity.START))
        val ink = Colors.INK
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(108.dp, 12.dp, 16.dp, 12.dp)
            minimumHeight = 80.dp
            addView(label(title, 17f, ink, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                setShadowLayer(8f, 0f, 1f, 0xCC000000.toInt())
            })
            if (sub != null) addView(label(sub, 14f, Colors.DIM).apply {
                maxLines = 1
                includeFontPadding = false
                setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 4.dp })
        }
        card.addView(texts, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        if (active) {
            // bouncing bars on the cover
            val pill = FrameLayout(this).apply {
                background = bgShape(0x99000000.toInt(), 10)
                setPadding(7.dp, 7.dp, 7.dp, 7.dp)
                addView(EqualizerView(this@MainActivity) { playing }, FrameLayout.LayoutParams(22.dp, 18.dp))
            }
            card.addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                setMargins(10.dp, 0, 0, 10.dp)
            })
        }
        return card
    }

    private fun songCard(title: CharSequence, sub: String?, active: Boolean, click: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 64.dp
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
            background = RippleDrawable(
                ColorStateList.valueOf(0x55FFFFFF),
                bgShape(if (active) Colors.CARD_ON else Colors.KEY), null
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
            addView(label(title, 17f, Colors.INK, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            })
            if (sub != null) addView(label(sub, 14f, Colors.DIM).apply {
                maxLines = 1
                includeFontPadding = false
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 4.dp })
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
            val pick = suggestRow(h) { pickSuggestion(h) }.apply { leadIcon(R.drawable.ic_history, Colors.DIM, 22) }
            val del = key("✕", Colors.PANEL, 56, 18f) {
                history.remove(h)
                store.saveHistory(history)
                renderSuggestions(q, live)
            }
            suggest.add(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(pick, LinearLayout.LayoutParams(0, -2, 1f))
                addView(del, LinearLayout.LayoutParams(56.dp, -1))
            })
        }
        fresh.forEach { s -> suggest.add(suggestRow(s) { pickSuggestion(s) }.apply { leadIcon(R.drawable.ic_search, Colors.DIM, 22) }) }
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
        key(keepFont(text), Colors.PANEL, 56, 17f, click).apply {
            setTextColor(color)
            typeface = Fonts.regular
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(12.dp, 10.dp, 12.dp, 10.dp)
            maxLines = 2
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
            // full title shown by default (YouTube titles max out at 100 characters, about 4 lines here);
            // only something absurdly long gets cut, and holding the card still reveals all of it
            val titleView = label(keepFont(r.title), 17f, bold = true).apply { maxLines = 5; ellipsize = TextUtils.TruncateAt.END }
            val subView = label(r.sub, 14f, Colors.DIM).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(titleView)
                addView(subView)
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), bgShape(Colors.PANEL), null)
                setPadding(8.dp, 8.dp, 12.dp, 8.dp)
                minimumHeight = 84.dp
                isClickable = true
                setOnClickListener { load(r.id, r.title); cameFromSearch = true }
                // hold a result to show its full title (hold again to shrink it back)
                setOnLongClickListener { v ->
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    val open = titleView.maxLines != Int.MAX_VALUE
                    titleView.maxLines = if (open) Int.MAX_VALUE else 5
                    subView.maxLines = if (open) Int.MAX_VALUE else 2
                    true
                }
                addView(img, LinearLayout.LayoutParams(68.dp, 68.dp))
                addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 12.dp })
            }
            results.add(item, top = if (i == 0) 0 else 8)
            r.thumb?.let { url -> loadThumb(url, img) }
        }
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

        /** 3:05.2, or 1:02:05.2 once past an hour. */
        fun fmt(t: Float, tenths: Boolean): String {
            if (t < 0f) return "–"
            val h = (t / 3600).toInt()
            val m = ((t - h * 3600) / 60).toInt()
            val s = t - h * 3600 - m * 60
            val sec = if (tenths) String.format(Locale.US, "%04.1f", s) else String.format(Locale.US, "%02d", s.toInt())
            return if (h > 0) String.format(Locale.US, "%d:%02d:%s", h, m, sec)
            else String.format(Locale.US, "%d:%s", m, sec)
        }
    }
}
