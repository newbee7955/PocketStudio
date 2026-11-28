package cn.suishen.workshop.live

import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.suishen.workshop.Models
import cn.suishen.workshop.VideoFrames
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealPoseClipTest {
    @Test
    fun importedRealClipCountsTwoCompletedSquats() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val video = File(ctx.noBackupFilesDir, "qa/pose_squats.mp4")
        assumeTrue("Optional external TFJS pose fixture", video.isFile)
        val frames = VideoFrames.from(video)
        val retriever = MediaMetadataRetriever()
        val rules = LiveRules.Squat()
        var count = 0
        var visible = 0
        try {
            retriever.setDataSource(video.path)
            val duration =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            var previous = -1L
            LiveInference(ctx, Models.ensure(ctx, "pose"), "squat").use { engine ->
                for (requested in 0L until duration step 200L) {
                    val pts = frames.closestUs(requested * 1000)
                    if (pts <= previous) continue
                    previous = pts
                    val bmp =
                        retriever.getFrameAtTime(pts, MediaMetadataRetriever.OPTION_CLOSEST)
                            ?: continue
                    try {
                        val knee = engine.observe(bmp, pts / 1000).knee
                        if (knee != null) visible++
                        if (rules.step(knee, pts / 1000)) count++
                    } finally {
                        bmp.recycle()
                    }
                }
            }
            assertTrue("可见姿态帧数 " + visible, visible > 45)
            assertEquals(2, count)
        } finally {
            retriever.release()
        }
    }
}
