package cn.suishen.workshop

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompactDownloadTest {
    @Test
    fun absentPoseModelDownloadsAndMatchesItsPinnedDigest() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val pack = Models.list(ctx).first { it.id == "pose" }
        assumeTrue(!pack.bundled)
        Models.remove(ctx, pack)
        val file = Models.ensure(ctx, "pose")
        val sha =
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
                "%02x".format(it)
            }
        assertEquals(pack.parts.single().sha, sha)
        assertTrue(Models.installed(ctx, pack))
    }
}
