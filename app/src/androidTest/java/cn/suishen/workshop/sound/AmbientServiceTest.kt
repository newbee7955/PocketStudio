package cn.suishen.workshop.sound

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.suishen.workshop.StudioStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AmbientServiceTest {
    @Test fun notificationStopsVisibleServiceAfterActivityGoesToBackgroundAndSavesCsv() = runBlocking {
        // This test deliberately opens the microphone. Run on the project's silent emulator.
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val tools = instrumentation.uiAutomation
        tools.grantRuntimePermission(ctx.packageName, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) tools.grantRuntimePermission(ctx.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val launch = requireNotNull(ctx.packageManager.getLaunchIntentForPackage(ctx.packageName))
        val title = "后台监听验收-" + UUID.randomUUID()
        val store = StudioStore.get(ctx)
        val key = "sound/env/test-" + title
        ActivityScenario.launch<Activity>(launch).use { screen ->
            try {
                screen.onActivity { AmbientMonitor.start(it, SoundDraft(title = title), null, key) }
                suspend fun awaitRecording(): AmbientStatus {
                    val state = withTimeout(30000) { AmbientMonitor.status.first { it.message == "后台监听中" || it.token.isEmpty() } }
                    assertEquals(state.message, "后台监听中", state.message)
                    return state
                }
                awaitRecording()
                screen.moveToState(Lifecycle.State.CREATED)
                delay(1200)
                assertTrue(AmbientMonitor.status.value.token.isNotEmpty())
                val manager = ctx.getSystemService(NotificationManager::class.java)
                val notice = manager.activeNotifications.single { it.notification.channelId == AmbientMonitor.channel }.notification
                assertTrue((notice.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0)
                val stop = notice.actions.single { it.title == "停止并保存" }
                stop.actionIntent.send()
                val finished = withTimeout(20000) { AmbientMonitor.status.first { it.token.isEmpty() && it.work?.title == title } }
                val work = requireNotNull(store.dao.work(requireNotNull(finished.work).id))
                assertEquals("env", work.tool)
                assertEquals("text/csv", work.mime)
                assertTrue(File(requireNotNull(work.outputPath)).readText().startsWith("time_ms,label,confidence"))
                assertTrue(org.json.JSONObject(work.data).getLong("durationMs") > 0)
                withTimeout(5000) { while (manager.activeNotifications.any { it.notification.channelId == AmbientMonitor.channel }) delay(50) }
                screen.moveToState(Lifecycle.State.RESUMED)
                screen.onActivity { AmbientMonitor.start(it, SoundDraft(title = title), work, key) }
                val second = awaitRecording()
                // A notification from the first recording must not interrupt the next one.
                stop.actionIntent.send()
                delay(350)
                assertEquals(second.token, AmbientMonitor.status.value.token)
                assertFalse(AmbientMonitor.status.value.stopping)
                screen.onActivity { AmbientMonitor.stop(second.token) }
                val edited = withTimeout(20000) { AmbientMonitor.status.first { it.token.isEmpty() && it.work?.id == work.id } }
                File(requireNotNull(edited.work?.outputPath)).delete()
                store.dao.deleteWork(work.id)
                File(requireNotNull(work.outputPath)).delete()
            } finally {
                instrumentation.runOnMainSync { AmbientMonitor.current?.let { AmbientMonitor.stop(it.token) } }
            }
        }
        Unit
    }
}
