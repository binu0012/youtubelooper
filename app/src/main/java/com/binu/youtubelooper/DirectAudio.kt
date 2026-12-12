package com.binu.youtubelooper

import android.net.Uri
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.source.dash.DashMediaSource
import com.google.android.exoplayer2.source.dash.DefaultDashChunkSource
import com.google.android.exoplayer2.source.dash.manifest.DashManifestParser
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.ByteArrayInputStream

/** A song's raw audio, found the same way NewPipe does it. */
class Resolved(
    val id: String,
    val url: String,
    val manifest: String?,
    val title: String,
    val thumb: String?,
    val chapters: List<Chapter>,
)

object DirectAudio {

    /** Network work: call off the main thread. */
    fun resolve(id: String): Resolved {
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
        val best = pickBest(info)
        val manifest = try {
            best.itagItem?.let {
                YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(best.content, it, info.duration)
            }
        } catch (e: Exception) {
            null
        }
        val thumb = info.thumbnails.maxByOrNull { it.height }?.url
        return Resolved(id, best.content, manifest, info.name ?: "", thumb, chaptersOf(info))
    }

    fun pickBest(info: StreamInfo): AudioStream {
        val streams = info.audioStreams.filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
        }
        if (streams.isEmpty()) throw IllegalStateException("No audio found")
        val best = streams.sortedWith(
            compareByDescending<AudioStream> {
                it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL
            }
                // prefer Opus (about 160 kbps, YouTube's best), then highest bitrate
                .thenByDescending { it.format == MediaFormat.WEBMA_OPUS || it.format == MediaFormat.OPUS || it.format == MediaFormat.WEBMA }
                .thenByDescending { it.averageBitrate }
        ).first()
        return best
    }

    fun chaptersOf(info: StreamInfo): List<Chapter> = try {
        info.streamSegments.orEmpty()
            .map { Chapter(it.title ?: "", it.startTimeSeconds.toFloat()) }
            .sortedBy { it.start }
    } catch (e: Exception) {
        emptyList()
    }

    /** Just the chapters, for songs that play in YouTube's own player. */
    fun chapters(id: String): List<Chapter> = try {
        chaptersOf(StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id"))
    } catch (e: Exception) {
        emptyList()
    }

    fun mediaSource(r: Resolved): MediaSource {
        val item = MediaItem.Builder().setUri(Uri.parse(r.url)).setCustomCacheKey(r.id).build()
        r.manifest?.let { text ->
            try {
                val ds = YoutubeHttpDataSource.Factory()
                    .setRangeParameterEnabled(true)
                    .setRnParameterEnabled(true)
                val manifest = DashManifestParser().parse(Uri.parse(""), ByteArrayInputStream(text.toByteArray()))
                return DashMediaSource.Factory(DefaultDashChunkSource.Factory(ds), ds)
                    .createMediaSource(manifest, item)
            } catch (e: Exception) {
                // fall through to the simpler source
            }
        }
        val ds = YoutubeHttpDataSource.Factory()
            .setRangeParameterEnabled(false)
            .setRnParameterEnabled(true)
        return ProgressiveMediaSource.Factory(ds).createMediaSource(item)
    }
}
