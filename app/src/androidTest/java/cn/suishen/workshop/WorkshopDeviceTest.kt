package cn.suishen.workshop

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkshopDeviceTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test
    fun workbenchNavigatesAndToolSearchFindsRehearsal() {
        app.onNodeWithText("随身工坊").assertExists()
        app.onNodeWithText("工具", useUnmergedTree = true).performClick()
        app.onNode(hasSetTextAction()).performTextInput("排练")
        app.onNodeWithText("AI 动作排练").assertExists()
        app.onNodeWithText("拍照盘点").assertDoesNotExist()
    }

    @Test
    fun allFifteenToolsHaveNativeEntryPages() {
        val store = StudioStore.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val prior = store.draft("rehearsal")
        store.setDraft("rehearsal", null)
        try {
            app.onNodeWithText("工具", useUnmergedTree = true).performClick()
            for (tool in catalog) {
                app.onNode(hasSetTextAction()).performTextReplacement(tool.name)
                app.onNode(hasText(tool.name) and hasClickAction() and !hasSetTextAction())
                    .performScrollTo()
                    .performClick()
                if (tool.id == "rehearsal")
                    app.onAllNodesWithText("动作要求", substring = true).onFirst().assertExists()
                else app.onAllNodesWithText(tool.name).onFirst().assertExists()
                app.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                app.waitForIdle()
            }
        } finally {
            store.setDraft("rehearsal", prior)
        }
    }

    @Test
    fun noteRunsLanguageDetectionThenSavesReopensAndFeedsTextToSpeech() {
        val store = StudioStore.get(InstrumentationRegistry.getInstrumentation().targetContext)
        app.onNodeWithText("工具", useUnmergedTree = true).performClick()
        app.onNode(hasSetTextAction()).performTextReplacement("笔记整理")
        app.onNode(hasText("笔记整理") and hasClickAction() and !hasSetTextAction())
            .performScrollTo()
            .performClick()
        app.onNodeWithText("填入示例").performScrollTo().performClick()
        app.onNodeWithText("提取要点").performScrollTo().performClick()
        app.waitUntil(30000) {
            app.onAllNodesWithText("原文语言", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        app.onNodeWithText("作品名称").performScrollTo().performTextReplacement("交付测试笔记")
        app.onNodeWithText("保存笔记").performScrollTo().performClick()
        app.waitUntil(15000) { app.onAllNodesWithText("作品详情").fetchSemanticsNodes().isNotEmpty() }
        val saved = runBlocking { store.works.first().first { it.title == "交付测试笔记" } }
        try {
            val work = runBlocking { store.watch(saved.id).first()!! }
            assertTrue(java.io.File(work.outputPath!!).readText().contains("周五"))
            assertTrue(org.json.JSONObject(work.data).getString("language").startsWith("zh"))
            app.onNodeWithText("用于台词试音").performScrollTo().performClick()
            app.onAllNodesWithText("周五", substring = true).onFirst().assertExists()
        } finally {
            runBlocking { store.removeWork(saved) }
        }
    }
}
