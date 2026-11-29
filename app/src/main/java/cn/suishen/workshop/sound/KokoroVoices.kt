package cn.suishen.workshop.sound

internal object KokoroVoices {
    const val modelId = "kokoro-int8-multi-lang-v1_1"
    const val version = "$modelId · 05d793700b0b · sherpa-onnx 2.0.3"
    const val legacyVersion = "vits-icefall-zh-aishell3 · 5511d651b784 · sherpa-onnx 2.0.3"
    val female = 3..57
    val male = 58..102

    fun belongsToModel(version: String) = version.substringBefore(" · ") == modelId
    fun isChinese(id: Int) = id in female || id in male
    fun label(id: Int): String {
        val (group, first) = if (id in male) "男声" to male.first else "女声" to female.first
        return "$group " + (id - first + 1).toString().padStart(2, '0')
    }
}
