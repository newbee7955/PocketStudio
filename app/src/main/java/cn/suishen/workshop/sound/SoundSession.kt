package cn.suishen.workshop.sound

import android.content.Context
import android.media.*
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal class SoundSession(private val ctx: Context, private val scope: CoroutineScope) {
    var activity by mutableStateOf("")
        private set
    var message by mutableStateOf("")
    var playing by mutableStateOf(false)
        private set
    val activeMic = AtomicBoolean(false)
    private val micToken = java.util.UUID.randomUUID().toString()
    private var worker: Job? = null
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private val manager = ctx.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val finishClip = Runnable { stopPlayback() }
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    fun run(label: String, block: suspend () -> Unit) {
        if (activity.isNotEmpty()) return
        stopPlayback()
        activity = label
        message = ""
        worker = scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.localizedMessage ?: "音频处理失败" }
            catch (e: LinkageError) { message = "此设备无法加载本机语音运行库" }
            finally {
                if (activeMic.getAndSet(false) || !playing) abandonFocus()
                MicLease.shared.release(micToken)
                activity = ""
            }
        }
    }

    private fun abandonFocus() {
        focus?.let { manager.abandonAudioFocusRequest(it) }
        focus = null
    }
    private fun takeFocus(mode: Int) {
        abandonFocus()
        val request = AudioFocusRequest.Builder(mode).setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0) {
                    activeMic.set(false)
                    stopPlayback()
                }
            }, handler).build()
        check(manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "暂时无法取得音频焦点，请稍后重试" }
        focus = request
    }
    fun startMic() {
        check(MicLease.shared.take(micToken)) { "另一次监听或录音正在使用麦克风，请先停止" }
        takeFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        activeMic.set(true)
    }
    fun stopMic() { activeMic.set(false) }
    fun cancel() { stopMic(); worker?.cancel(); stopPlayback() }
    fun stopPlayback() {
        handler.removeCallbacks(finishClip)
        player?.release()
        player = null
        playing = false
        if (!activeMic.get()) abandonFocus()
    }
    fun preview(file: File, start: Long = 0, end: Long? = null) {
        run("准备试听") {
            val media = MediaPlayer()
            try {
                withContext(Dispatchers.IO) {
                    media.setAudioAttributes(attrs)
                    media.setDataSource(file.absolutePath)
                    media.prepare()
                }
                takeFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                player = media
                media.setOnCompletionListener { if (it === player) stopPlayback() }
                media.setOnErrorListener { who, _, _ ->
                    if (who === player) { stopPlayback(); message = "此音轨无法播放" }
                    true
                }
                fun begin() {
                    if (media !== player) return
                    media.start()
                    playing = true
                    if (end != null) handler.postDelayed(finishClip, (end - start).coerceAtLeast(1))
                }
                if (start > 0) {
                    media.setOnSeekCompleteListener { begin() }
                    // Keep focus while the asynchronous seek is in progress.
                    playing = true
                    media.seekTo(start, MediaPlayer.SEEK_CLOSEST)
                } else begin()
            } catch (t: Throwable) {
                if (player === media) stopPlayback() else media.release()
                throw t
            }
        }
    }
    fun background() {
        if (activeMic.get()) stopMic() else if (activity == "准备试听") worker?.cancel()
        stopPlayback()
    }
}
