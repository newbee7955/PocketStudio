package cn.suishen.workshop.sound

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.*
import android.net.Uri
import android.os.*
import androidx.annotation.MainThread
import cn.suishen.workshop.StudioStore
import cn.suishen.workshop.Work
import cn.suishen.workshop.clockText
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal data class AmbientStatus(
    val token: String = "", val message: String = "", val count: Int = 0,
    val latest: String = "", val stopping: Boolean = false, val work: Work? = null
)
internal class AmbientRequest(val draft: SoundDraft, val base: Work, val draftKey: String) {
    val token = UUID.randomUUID().toString()
    val keep = AtomicBoolean(true)
}

/** Commands and UI status are serialized on the main thread. The audio loop reads only keep. */
internal object AmbientMonitor {
    const val channel = "workshop-environment"
    const val stopAction = "cn.suishen.workshop.AMBIENT_STOP"
    val status = MutableStateFlow(AmbientStatus())
    var current: AmbientRequest? = null
        private set

    fun notificationsVisible(ctx: Context): Boolean {
        val manager = ctx.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(channel) == null)
            manager.createNotificationChannel(NotificationChannel(channel, "环境声监听", NotificationManager.IMPORTANCE_LOW))
        return manager.areNotificationsEnabled() && manager.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    @MainThread fun start(ctx: Context, draft: SoundDraft, existing: Work?, draftKey: String) {
        check(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "请允许使用麦克风" }
        check(notificationsVisible(ctx)) { "通知已关闭，请打开环境声监听通知，或使用仅前台监听。" }
        check(current == null) { "已有后台监听正在进行" }
        val config = SoundDraft(title = draft.title.trim(), filter = draft.filter, vibrate = draft.vibrate, sourceName = "后台麦克风", analyzed = true)
        val request = AmbientRequest(config, existing ?: Work(tool = "env", title = config.title), draftKey)
        check(MicLease.shared.take(request.token)) { "麦克风正被当前录音或监听占用" }
        current = request
        status.value = AmbientStatus(token = request.token, message = "正在启动后台监听")
        try {
            val component = ctx.startForegroundService(Intent(ctx, AmbientListenService::class.java).putExtra("token", request.token))
            check(component != null) { "设备无法启动后台监听" }
        } catch (e: Exception) {
            finish(request, null, "未能启动后台监听")
            throw e
        }
    }
    @MainThread fun stop(token: String, reason: String = "正在停止并保存") {
        val request = current ?: return
        if (request.token != token || !request.keep.getAndSet(false)) return
        status.value = status.value.copy(stopping = true, message = reason)
    }
    @MainThread fun finish(request: AmbientRequest, work: Work?, message: String) {
        MicLease.shared.release(request.token)
        if (current !== request) return
        current = null
        status.value = AmbientStatus(work = work, message = message)
    }
}

class AmbientListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val noticeId = 29081
    private var owner: AmbientRequest? = null
    private var focus: AudioFocusRequest? = null
    private var watchdog: Job? = null
    private var startedWall = 0L

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getStringExtra("token")
        if (intent?.action == AmbientMonitor.stopAction) {
            token?.let { AmbientMonitor.stop(it) }
            if (owner == null && AmbientMonitor.current == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val request = AmbientMonitor.current
        if (owner != null) return START_NOT_STICKY
        if (request == null || request.token != token) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        owner = request
        try {
            check(AmbientMonitor.notificationsVisible(this)) { "环境声监听通知已关闭" }
            startedWall = System.currentTimeMillis()
            val notification = notice(request, "正在准备麦克风")
            if (Build.VERSION.SDK_INT >= 30) startForeground(noticeId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(noticeId, notification)
            scope.launch { capture(request) }
        } catch (e: Exception) {
            AmbientMonitor.finish(request, null, e.localizedMessage ?: "后台监听启动失败")
            owner = null
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notice(request: AmbientRequest, info: String): Notification {
        val stop = Intent(this, AmbientListenService::class.java).setAction(AmbientMonitor.stopAction)
            .setData(Uri.parse("workshop://ambient/" + request.token)).putExtra("token", request.token)
        val action = PendingIntent.getService(this, 0, stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(this, AmbientMonitor.channel)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("环境声监听 · " + request.draft.filter)
            .setContentText(info).setOngoing(true).setOnlyAlertOnce(true)
            .setWhen(startedWall).setUsesChronometer(true).setShowWhen(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause), "停止并保存", action).build())
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setContentIntent(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        return builder.build()
    }

    private suspend fun capture(request: AmbientRequest) {
        val store = StudioStore.get(this)
        val manager = getSystemService(AudioManager::class.java)
        val notices = getSystemService(NotificationManager::class.java)
        val events = mutableListOf<SoundEvent>()
        var started = 0L
        var duration = 0L
        var lastWork: Work? = null
        var output: File? = null
        var message = ""
        suspend fun save(ms: Long) {
            val snapshot = request.draft.copy(duration = ms, events = events.toList())
            lastWork = withContext(Dispatchers.IO) {
                val file = output ?: store.newFile("csv").also { output = it }
                val pending = File(file.path + ".part")
                try {
                    pending.writeText(eventsCsv(snapshot.events))
                    Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally { pending.delete() }
                store.save(request.base.copy(title = snapshot.title, data = snapshot.json("env"), mime = "text/csv",
                    mediaPath = null, outputPath = file.absolutePath, summary = events.size.toString() + " 个声音事件 · " + clockText(ms)))
            }
        }
        try {
            if (request.keep.get()) {
                val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                val audioFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs).setOnAudioFocusChangeListener({ change ->
                        if (change < 0) AmbientMonitor.stop(request.token, "音频焦点已中断，正在保存")
                    }, Handler(Looper.getMainLooper())).build()
                check(manager.requestAudioFocus(audioFocus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "暂时无法取得音频焦点" }
                focus = audioFocus
                watchdog = scope.launch {
                    while (request.keep.get()) {
                        delay(1500)
                        if (!AmbientMonitor.notificationsVisible(this@AmbientListenService))
                            AmbientMonitor.stop(request.token, "通知已关闭，正在保存")
                    }
                }
                duration = listen(this, request.draft.filter, request.keep::get, onReady = {
                    withContext(Dispatchers.Main.immediate) {
                        started = SystemClock.elapsedRealtime()
                        save(0)
                        if (request.keep.get()) {
                            AmbientMonitor.status.value = AmbientMonitor.status.value.copy(message = "后台监听中")
                            notices.notify(noticeId, notice(request, "麦克风正在监听，已记录 0 个事件"))
                        }
                    }
                }) { event ->
                    withContext(Dispatchers.Main.immediate) {
                        events.add(event)
                        save(event.ms)
                        val label = localLabel(event.label)
                        AmbientMonitor.status.value = AmbientMonitor.status.value.copy(count = events.size, latest = label)
                        notices.notify(noticeId, notice(request, "已记录 " + events.size + " 个事件 · " + label))
                        if (request.draft.vibrate) {
                            val vibrator = getSystemService(Vibrator::class.java)
                            if (vibrator.hasVibrator()) vibrator.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE))
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            message = "后台监听已中断"
        } catch (e: Exception) {
            message = e.localizedMessage ?: "后台监听失败"
        } catch (e: LinkageError) {
            message = "无法加载本机声音模型"
        } finally {
            watchdog?.cancel()
            focus?.let { manager.abandonAudioFocusRequest(it) }
            focus = null
            withContext(NonCancellable) {
                if (started != 0L) {
                    try {
                        save(if (duration > 0) duration else SystemClock.elapsedRealtime() - started)
                        store.setDraft(request.draftKey, null)
                    } catch (e: Exception) { message = e.localizedMessage ?: "保存作品失败" }
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                owner = null
                // Stop this instance before advertising that a new session can start.
                stopSelf()
                val result = if (message.isNotBlank()) message else if (lastWork != null) "后台监听记录已保存" else "已取消后台监听"
                AmbientMonitor.finish(request, lastWork, result)
            }
        }
    }

    override fun onDestroy() {
        owner?.let { AmbientMonitor.stop(it.token) }
        scope.cancel()
        super.onDestroy()
    }
}
