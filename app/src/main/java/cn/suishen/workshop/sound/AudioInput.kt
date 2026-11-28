package cn.suishen.workshop.sound

import android.annotation.SuppressLint
import android.media.*
import kotlinx.coroutines.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal const val SOUND_RATE = 16000

/** Streams interleaved decoder output to a bounded mono, 16 kHz buffer. Phase survives packet boundaries. */
private class PcmReader(val emit: suspend (FloatArray) -> Unit) {
    var frames = 0L
    private var output = FloatArray(2048)
    private var used = 0
    private var prev = 0f
    private var inputIndex = 0L
    private var next = 0L
    private var lastRate = 0

    suspend fun accept(buffer: ByteBuffer, format: MediaFormat) {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        require(rate > 0 && channels > 0) { "音轨采样格式无效" }
        if (rate != lastRate) {
            lastRate = rate
            inputIndex = 0L
            next = 0L
        }
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
        val bytes = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> error("音轨使用了暂不支持的 PCM 格式")
        }
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        while (buffer.remaining() >= channels * bytes) {
            var mono = 0f
            repeat(channels) {
                mono += when (encoding) {
                    AudioFormat.ENCODING_PCM_FLOAT -> buffer.float
                    AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 255) - 128) / 128f
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                        val low = buffer.get().toInt() and 255
                        val mid = buffer.get().toInt() and 255
                        ((buffer.get().toInt() shl 16) or (mid shl 8) or low) / 8388608f
                    }
                    AudioFormat.ENCODING_PCM_32BIT -> buffer.int / 2147483648f
                    else -> buffer.short / 32768f
                }
            }
            mono /= channels
            val pos = inputIndex * SOUND_RATE
            while (next <= pos) {
                val weight = (pos - next).toFloat() / SOUND_RATE
                output[used++] = mono + (prev - mono) * weight
                frames++
                next += rate
                if (used == output.size) flush()
            }
            inputIndex++
            prev = mono
        }
    }

    suspend fun flush() {
        if (used == 0) return
        currentCoroutineContext().ensureActive()
        emit(if (used == output.size) output else output.copyOf(used))
        output = FloatArray(2048)
        used = 0
    }
}

internal suspend fun decodeAudio(file: File, emit: suspend (FloatArray) -> Unit): Long = withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?: error("所选文件没有可读取的音轨")
        extractor.selectTrack(index)
        val format = extractor.getTrackFormat(index)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: error("缺少音轨格式")
        val reader = PcmReader(emit)
        if (mime == "audio/raw") {
            var input = ByteBuffer.allocate(65536)
            while (extractor.sampleTime >= 0) {
                ensureActive()
                val size = extractor.sampleSize
                require(size <= 8 * 1024 * 1024) { "音轨数据包过大" }
                if (size > input.capacity()) input = ByteBuffer.allocate(size.toInt())
                input.clear()
                val n = extractor.readSampleData(input, 0)
                if (n < 0) break
                input.position(0).limit(n)
                reader.accept(input, format)
                extractor.advance()
            }
        } else {
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var pcmFormat = format
                while (true) {
                    ensureActive()
                    if (!inputDone) {
                        val slot = codec.dequeueInputBuffer(10000)
                        if (slot >= 0) {
                            val input = checkNotNull(codec.getInputBuffer(slot))
                            input.clear()
                            val size = extractor.readSampleData(input, 0)
                            inputDone = size < 0
                            codec.queueInputBuffer(slot, 0, maxOf(0, size), maxOf(0, extractor.sampleTime),
                                if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            if (!inputDone) extractor.advance()
                        }
                    }
                    val slot = codec.dequeueOutputBuffer(info, 10000)
                    if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) pcmFormat = codec.outputFormat
                    if (slot >= 0) {
                        try {
                            if (info.size > 0) {
                                val output = checkNotNull(codec.getOutputBuffer(slot))
                                output.position(info.offset).limit(info.offset + info.size)
                                reader.accept(output, pcmFormat)
                            }
                        } finally { codec.releaseOutputBuffer(slot, false) }
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            } finally { codec.release() }
        }
        reader.flush()
        check(reader.frames > 0) { "音轨中没有可读取的声音" }
        reader.frames
    } finally { extractor.release() }
}

/** AudioRecord is held only by the caller's foreground coroutine. Reads last at most 32 ms. */
@SuppressLint("MissingPermission")
internal suspend fun microphone(keep: () -> Boolean, onReady: suspend () -> Unit = {}, emit: suspend (FloatArray) -> Unit) = withContext(Dispatchers.IO) {
    val minimum = AudioRecord.getMinBufferSize(SOUND_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    check(minimum > 0) { "设备没有可用的 16 kHz 麦克风" }
    val mic = AudioRecord(MediaRecorder.AudioSource.MIC, SOUND_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 2, 4096))
    try {
        check(mic.state == AudioRecord.STATE_INITIALIZED) { "麦克风初始化失败，请检查权限或占用情况" }
        mic.startRecording()
        check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风正被其他应用占用" }
        onReady()
        val block = ShortArray(512)
        while (keep()) {
            ensureActive()
            val n = mic.read(block, 0, block.size, AudioRecord.READ_NON_BLOCKING)
            check(n >= 0) { "麦克风连接已中断" }
            if (n == 0) delay(8) else emit(FloatArray(n) { block[it] / 32768f })
        }
    } finally {
        if (mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) runCatching { mic.stop() }
        mic.release()
    }
}

private fun RandomAccessFile.writeWaveHeader(): Long {
    val size = (length() - 44).coerceAtLeast(0).toInt()
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(SOUND_RATE).putInt(SOUND_RATE * 2).putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(size)
    seek(0)
    write(header.array())
    seek(length())
    return size.toLong() * 1000 / (2 * SOUND_RATE)
}

internal suspend fun recordWave(out: File, checkpoint: suspend (Long) -> Unit = {}, keep: () -> Boolean): Long = withContext(Dispatchers.IO) {
    var usable = false
    try {
        RandomAccessFile(out, "rw").use { target ->
            target.setLength(0)
            target.writeWaveHeader()
            var nextHeader = 44L
            var duration = 0L
            try {
                microphone(keep) { samples ->
                    val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                    samples.forEach { bytes.putShort((it * 32768f).roundToInt().coerceIn(-32768, 32767).toShort()) }
                    require(target.length() + bytes.capacity() < Int.MAX_VALUE - 36) { "录音已达 WAV 文件大小上限" }
                    target.write(bytes.array())
                    if (target.length() >= nextHeader) {
                        duration = target.writeWaveHeader()
                        usable = true
                        checkpoint(duration)
                        nextHeader = target.length() + SOUND_RATE * 2
                    }
                }
            } finally {
                if (target.length() > 44) {
                    duration = target.writeWaveHeader()
                    usable = true
                }
            }
            check(usable) { "没有录到声音，请重试" }
            duration
        }
    } finally { if (!usable) out.delete() }
}
