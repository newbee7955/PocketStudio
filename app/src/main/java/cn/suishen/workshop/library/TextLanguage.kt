package cn.suishen.workshop.library

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import cn.suishen.workshop.Models
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.languagedetector.LanguageDetector
import kotlinx.coroutines.*

object TextLanguage {
    suspend fun detect(ctx: Context, text: String): String =
        withContext(Dispatchers.Main.immediate) {
            val modelPath = Models.ensure(ctx, "lang-id").absolutePath
            val answer = CompletableDeferred<String>()
            val reply =
                Messenger(
                    Handler(Looper.getMainLooper()) { msg ->
                        answer.complete(msg.data.getString("language").orEmpty())
                        true
                    }
                )
            val connection =
                object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                        val request =
                            Message.obtain().apply {
                                replyTo = reply
                                data =
                                    Bundle().apply {
                                        putString("text", text.take(4000))
                                        putString("model", modelPath)
                                    }
                            }
                        try {
                            Messenger(binder).send(request)
                        } catch (e: RemoteException) {
                            answer.complete("")
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName) {
                        answer.complete("")
                    }

                    override fun onBindingDied(name: ComponentName) {
                        answer.complete("")
                    }

                    override fun onNullBinding(name: ComponentName) {
                        answer.complete("")
                    }
                }
            if (
                !ctx.bindService(
                    Intent(ctx, LanguageDetectionService::class.java),
                    connection,
                    Context.BIND_AUTO_CREATE,
                )
            )
                return@withContext ""
            try {
                withTimeoutOrNull(20000) { answer.await() } ?: ""
            } finally {
                ctx.unbindService(connection)
            }
        }
}

/** The text and vision Tasks JNI libraries register separate native calculator sets. */
class LanguageDetectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val incoming by lazy {
        Messenger(
            Handler(Looper.getMainLooper()) { msg ->
                val client = msg.replyTo
                val text = msg.data.getString("text").orEmpty()
                val model = msg.data.getString("model").orEmpty()
                scope.launch {
                    val answer =
                        try {
                            detectText(text, model)
                        } catch (e: Exception) {
                            ""
                        } catch (e: LinkageError) {
                            ""
                        }
                    val result =
                        Message.obtain().apply {
                            data = Bundle().apply { putString("language", answer) }
                        }
                    try {
                        client?.send(result)
                    } catch (_: RemoteException) {}
                }
                true
            }
        )
    }

    override fun onBind(intent: Intent): IBinder = incoming.binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun detectText(text: String, model: String): String {
        val ctx = applicationContext
        val base = BaseOptions.builder().setModelAssetPath(model).build()
        val options =
            LanguageDetector.LanguageDetectorOptions.builder()
                .setBaseOptions(base)
                .setScoreThreshold(.5f)
                .build()
        return LanguageDetector.createFromOptions(ctx, options).use {
            it.detect(text.take(4000))
                .languagesAndScores()
                .maxByOrNull { p -> p.probability() }
                ?.languageCode()
                .orEmpty()
        }
    }
}
