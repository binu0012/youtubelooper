package com.binu.youtubelooper

import android.media.MediaDescription
import android.media.browse.MediaBrowser
import android.os.Bundle
import android.service.media.MediaBrowserService

/**
 * What Android Auto talks to. It lists your library (My songs with their loops, playlists,
 * recently played, offline songs) and plays your picks through the shared Engine. The car draws
 * its own screens; the Play/Pause, ±10s and Loop buttons come from the Engine's media session.
 */
class CarService : MediaBrowserService() {

    override fun onCreate() {
        super.onCreate()
        Engine.carConnected = true
        Engine.player(this)
        sessionToken = Engine.session(this).sessionToken
    }

    override fun onDestroy() {
        Engine.carConnected = false
        super.onDestroy()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?) = BrowserRoot(ROOT, null)

    private fun item(id: String, title: String, sub: String?, playable: Boolean): MediaBrowser.MediaItem {
        val d = MediaDescription.Builder().setMediaId(id).setTitle(title.ifBlank { "Untitled" })
        if (!sub.isNullOrBlank()) d.setSubtitle(sub)
        return MediaBrowser.MediaItem(
            d.build(),
            if (playable) MediaBrowser.MediaItem.FLAG_PLAYABLE else MediaBrowser.MediaItem.FLAG_BROWSABLE
        )
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) {
        val store = LoopStore(this)
        val favs = store.favorites()
        val loops = store.all()
        val playlists = store.playlists()
        val offline = Offline(this)
        val out = mutableListOf<MediaBrowser.MediaItem>()

        // a song with saved loops opens to "Whole song" + its loops; otherwise it just plays
        fun song(f: Favorite): MediaBrowser.MediaItem {
            val n = loops.count { it.id == f.id }
            val tags = listOfNotNull(
                if (n > 0) "$n loop${if (n == 1) "" else "s"}" else null,
                if (offline.has(f.id)) "Offline" else null
            ).joinToString(" · ")
            return if (n > 0) item("songloops:${f.id}", f.title, tags, false)
            else item("song:${f.id}", f.title, tags, true)
        }

        when {
            parentId == ROOT -> {
                out += item("recent", "Recently played", null, false)
                out += item("mysongs", "My songs", "${favs.size} songs", false)
                out += item("playlists", "Playlists", "${playlists.size}", false)
                out += item("offline", "Offline", null, false)
            }
            parentId == "mysongs" -> favs.forEach { out += song(it) }
            parentId == "playlists" -> playlists.forEach { out += item("pl:${it.name}", it.name, "${it.ids.size} songs", false) }
            parentId.startsWith("pl:") -> playlists.firstOrNull { "pl:${it.name}" == parentId }?.ids
                ?.mapNotNull { id -> favs.firstOrNull { it.id == id } }?.forEach { out += song(it) }
            parentId == "recent" -> store.recent().take(20).forEach { out += item("song:${it.id}", it.title, null, true) }
            parentId == "offline" -> favs.filter { offline.has(it.id) }.forEach { out += item("song:${it.id}", it.title, "Offline", true) }
            parentId.startsWith("songloops:") -> {
                val id = parentId.removePrefix("songloops:")
                val name = favs.firstOrNull { it.id == id }?.title ?: ""
                out += item("song:$id", "Whole song", name, true)
                loops.filter { it.id == id }.sortedWith(compareBy({ it.a }, { it.b })).forEach { l ->
                    val times = "${MainActivity.fmt(l.a, true)} – ${MainActivity.fmt(l.b, true)}"
                    out += item(
                        "loop:$id:${(l.a * 1000).toLong()}:${(l.b * 1000).toLong()}",
                        l.name.ifBlank { times }, if (l.name.isBlank()) name else times, true
                    )
                }
            }
        }
        result.sendResult(out)
    }

    companion object { const val ROOT = "root" }
}
