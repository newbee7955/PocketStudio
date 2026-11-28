package cn.suishen.workshop

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File

/** Presentation timestamps from the compressed video track, including variable-rate recordings. */
class VideoFrames private constructor(private val timestamps: LongArray) {
    fun closestUs(targetUs: Long): Long {
        val found = timestamps.binarySearch(targetUs)
        if (found >= 0) return timestamps[found]
        val next = -found - 1
        if (next == 0) return timestamps.first()
        if (next == timestamps.size) return timestamps.last()
        val before = timestamps[next - 1]
        val after = timestamps[next]
        return if (targetUs - before <= after - targetUs) before else after
    }

    companion object {
        fun from(file: File) = read { it.setDataSource(file.absolutePath) }

        fun from(ctx: Context, uri: Uri) = read { it.setDataSource(ctx, uri, null) }

        fun fromAsset(ctx: Context, name: String) = read { ex ->
            ctx.assets.openFd(name).use {
                ex.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
        }

        private fun read(open: (MediaExtractor) -> Unit): VideoFrames {
            val ex = MediaExtractor()
            try {
                open(ex)
                val track =
                    (0 until ex.trackCount).firstOrNull {
                        ex.getTrackFormat(it)
                            .getString(MediaFormat.KEY_MIME)
                            ?.startsWith("video/") == true
                    }
                require(track != null) { "录像没有视频轨道" }
                ex.selectTrack(track)
                var pts = LongArray(2048)
                var count = 0
                while (ex.sampleTime >= 0) {
                    if (count == pts.size) pts = pts.copyOf(pts.size * 2)
                    pts[count++] = ex.sampleTime
                    if (!ex.advance()) break
                }
                require(count > 0) { "录像没有可用的视频帧" }
                return VideoFrames(pts.copyOf(count).apply { sort() })
            } finally {
                ex.release()
            }
        }
    }
}
