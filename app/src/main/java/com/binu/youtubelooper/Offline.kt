package com.binu.youtubelooper

import android.content.Context
import android.net.Uri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.upstream.DataSpec
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File

/** A song saved on the phone so it plays without internet. */
data class OfflineSong(val id: String, val title: String, val file: File, val thumb: File?, val chapters: List<Chapter>)

class Offline(context: Context) {
    private val dir = File(context.filesDir, "offline").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("offline", Context.MODE_PRIVATE)

    fun get(id: String): OfflineSong? = try {
        val o = JSONObject(prefs.getString(id, null) ?: return null)
        val f = File(dir, o.getString("file"))
        if (!f.exists()) null else {
            val thumb = o.optString("thumb").takeIf { it.isNotBlank() }?.let { File(dir, it) }?.takeIf { it.exists() }
            val arr = o.optJSONArray("chapters") ?: JSONArray()
            val ch = List(arr.length()) { i ->
                val c = arr.getJSONObject(i)
                Chapter(c.optString("t"), c.getDouble("s").toFloat())
            }
            OfflineSong(id, o.optString("title"), f, thumb, ch)
        }
    } catch (e: Exception) {
        null
    }

    fun has(id: String) = get(id) != null

    fun delete(id: String) {
        get(id)?.let { it.file.delete(); it.thumb?.delete() }
        prefs.edit().remove(id).apply()
    }

    /** Network work: call off the main thread. progress gets 0..100. */
    fun download(id: String, progress: (Int) -> Unit): OfflineSong {
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
        val best = DirectAudio.pickBest(info)
        val ext = best.format?.suffix ?: "m4a"
        val out = File(dir, "$id.$ext")
        val tmp = File(dir, "$id.part")
        val total = best.itagItem?.contentLength ?: -1L
        val uri = Uri.parse(best.content)
        val ds = YoutubeHttpDataSource.Factory()
            .setRangeParameterEnabled(true)
            .setRnParameterEnabled(true)
            .createDataSource()
        val buf = ByteArray(64 * 1024)
        tmp.outputStream().use { os ->
            var pos = 0L
            if (total > 0) {
                // fetch in 1 MB pieces, like NewPipe does
                while (pos < total) {
                    val len = minOf(1L shl 20, total - pos)
                    ds.open(DataSpec.Builder().setUri(uri).setPosition(pos).setLength(len).build())
                    try {
                        while (true) {
                            val n = ds.read(buf, 0, buf.size)
                            if (n == C.RESULT_END_OF_INPUT) break
                            os.write(buf, 0, n)
                            pos += n
                        }
                    } finally {
                        ds.close()
                    }
                    progress(((pos * 100) / total).toInt())
                }
            } else {
                ds.open(DataSpec.Builder().setUri(uri).build())
                try {
                    while (true) {
                        val n = ds.read(buf, 0, buf.size)
                        if (n == C.RESULT_END_OF_INPUT) break
                        os.write(buf, 0, n)
                        pos += n
                    }
                } finally {
                    ds.close()
                }
            }
            if (pos == 0L) throw IllegalStateException("Nothing downloaded")
        }
        out.delete()
        tmp.renameTo(out)

        // cover art
        var thumbFile: File? = null
        try {
            val url = info.thumbnails.maxByOrNull { it.height }?.url
            if (url != null) {
                val bytes = http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { it.body?.bytes() }
                if (bytes != null) thumbFile = File(dir, "$id.jpg").apply { writeBytes(bytes) }
            }
        } catch (e: Exception) { }

        val chapters = DirectAudio.chaptersOf(info)
        val arr = JSONArray()
        chapters.forEach { arr.put(JSONObject().put("t", it.title).put("s", it.start.toDouble())) }
        prefs.edit().putString(
            id,
            JSONObject()
                .put("title", info.name ?: "")
                .put("file", out.name)
                .put("thumb", thumbFile?.name ?: "")
                .put("chapters", arr)
                .toString()
        ).apply()
        return get(id) ?: throw IllegalStateException("Save failed")
    }
}
