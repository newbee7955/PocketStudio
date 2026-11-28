package cn.suishen.workshop

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExternalModelTest {
    @Test
    fun preparedChineseLanguageModelAnswersOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(AssistantEngine.configured(context) && AssistantEngine.mode(context) == "本机模型")
        val answer = AssistantEngine.reply(context, "从原句提取明确给出的颜色，只写颜色名称。", "椅子的颜色是蓝色。")
        assertTrue("模型回答 " + answer, answer.contains("蓝"))
    }
}
