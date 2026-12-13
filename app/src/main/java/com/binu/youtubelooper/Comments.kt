package com.binu.youtubelooper

import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem

/** One YouTube comment, ready to show. */
class Comment(
    val author: String,
    val avatar: String?,
    val html: String,
    val likes: String,
    val ago: String,
    val pinned: Boolean,
    val hearted: Boolean,
    val replyCount: Int,
    val replies: Page?,
)

class CommentPage(val items: List<Comment>, val next: Page?, val total: Int, val disabled: Boolean)

/** Reads comments the same way NewPipe does (no sign-in). Network: call off the main thread. */
object Comments {
    private fun url(id: String) = "https://www.youtube.com/watch?v=$id"

    private fun map(c: CommentsInfoItem): Comment {
        val av = c.uploaderAvatars.sortedBy { it.height }.firstOrNull { it.height >= 48 } ?: c.uploaderAvatars.firstOrNull()
        val likes = c.likeCount.let { n ->
            when {
                n < 0 -> ""
                n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000f).replace(".0M", "M")
                n >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", n / 1_000f).replace(".0K", "K")
                else -> n.toString()
            }
        }
        return Comment(
            c.uploaderName ?: "", av?.url, c.commentText.content(), likes,
            c.textualUploadDate ?: "", c.isPinned, c.isHeartedByUploader,
            c.replyCount.coerceAtLeast(0), c.replies
        )
    }

    fun first(id: String): CommentPage {
        val info = CommentsInfo.getInfo(ServiceList.YouTube, url(id))
        return CommentPage(
            info.relatedItems.map { map(it) },
            if (info.hasNextPage()) info.nextPage else null,
            info.commentsCount, info.isCommentsDisabled
        )
    }

    /** Next page of comments, or a page of replies (pass the comment's replies page). */
    fun more(id: String, page: Page): CommentPage {
        val p = CommentsInfo.getMoreItems(ServiceList.YouTube, url(id), page)
        return CommentPage(p.items.map { map(it) }, if (p.hasNextPage()) p.nextPage else null, -1, false)
    }
}
