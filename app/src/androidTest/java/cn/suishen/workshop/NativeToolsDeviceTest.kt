package cn.suishen.workshop

import android.graphics.Color
import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.suishen.workshop.library.*
import cn.suishen.workshop.vision.ImageEngine
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeToolsDeviceTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val store
        get() = StudioStore.get(context)

    @Test
    fun longChineseNotesRoundTripWithoutBlockingLibraryQueries() = runBlocking {
        val note = "这是需要校对的中文资料。".repeat(50000)
        val data = org.json.JSONObject().put("original", note).put("text", note).toString()
        val item = store.save(Work(tool = "notes", title = "长稿", data = data))
        try {
            assertTrue(store.dao.work(item.id)!!.data.length < 4096)
            assertEquals(data, store.watch(item.id).first()!!.data)
            assertTrue(store.works.first().any { it.id == item.id })
        } finally {
            store.removeWork(item)
        }
    }

    @Test
    fun deletingSharedSourcesPreservesSurvivingWorksAndLaterReleasesPrivateFiles() = runBlocking {
        val source = store.newFile("txt").apply { writeText("共享") }
        val asset = StudioAsset(title = "原件", mime = "text/plain", path = source.path)
        store.dao.put(asset)
        val output = store.newFile("txt").apply { writeText("副本") }
        val item =
            store.save(
                Work(
                    tool = "manual",
                    title = "摘录",
                    mediaPath = source.path,
                    outputPath = output.path,
                )
            )
        store.removeAsset(asset)
        assertTrue(source.exists())
        store.removeWork(item)
        assertFalse(source.exists())
        assertFalse(output.exists())
    }

    @Test
    fun chineseQueriesFindCoffeeAndRocketByActualPixelContent() = runBlocking {
        val a = store.sample("demo/coffee.png", "png")
        val b = store.sample("demo/rocket.jpg", "jpg")
        val items = ArrayList<StudioAsset>()
        try {
            items +=
                AssetIndex.addFile(
                    store,
                    StudioAsset(title = "A", mime = "image/png", path = a.path),
                )
            items +=
                AssetIndex.addFile(
                    store,
                    StudioAsset(title = "B", mime = "image/jpeg", path = b.path),
                )
            assertEquals("A", AssetIndex.visual(context, items, "一杯咖啡", null).first().asset.title)
            assertEquals(
                "B",
                AssetIndex.visual(context, items, "正在发射的火箭", null).first().asset.title,
            )
            assertEquals("A", AssetIndex.visual(context, items, "", a).first().asset.title)
        } finally {
            for (x in items) {
                store.dao.deleteAsset(x.id)
                File(x.indexed).delete()
            }
            a.delete()
            b.delete()
        }
    }

    @Test
    fun nativeModelsProducePortraitCutoutAndRecognizeCoffeeCup() = runBlocking {
        val portrait = store.sample("demo/astronaut.png", "png")
        val coffee = store.sample("demo/coffee.png", "png")
        try {
            val p = ImageEngine.read(portrait, 600)
            val c = ImageEngine.read(coffee, 600)
            val face = ImageEngine.faceCenter(context, p)
            assertNotNull(face)
            assertFalse(p.isRecycled)
            val mask = ImageEngine.mask(context, p, null)
            val cut = ImageEngine.cut(p, mask, emptyList())
            val id = ImageEngine.portrait(cut, face, false, Color.BLUE)
            assertEquals(295, id.width)
            assertEquals(413, id.height)
            assertTrue(ImageEngine.detect(context, c).any { it.name.contains("杯") })
            val sticker =
                ImageEngine.cut(c, ImageEngine.mask(context, c, PointF(.48f, .48f)), emptyList())
            var opaque = 0
            var transparent = 0
            for (x in 0 until sticker.width step 8) for (y in 0 until sticker.height step 8) {
                if (Color.alpha(sticker.getPixel(x, y)) > 127) opaque++ else transparent++
            }
            assertTrue(opaque > 10 && transparent > 10)
            for (bmp in listOf(p, c, mask, cut, id, sticker)) bmp.recycle()
        } finally {
            portrait.delete()
            coffee.delete()
        }
    }

    @Test
    fun documentSearchRetainsSourceParagraph() = runBlocking {
        val file = store.newFile("txt").apply { writeText("设备收货时核对数量。\n拍摄前准备好杯子和椅子。\n登记样品交接记录。") }
        val asset =
            AssetIndex.addFile(
                store,
                StudioAsset(title = "测试指南", mime = "text/plain", path = file.path),
            )
        try {
            val hit = AssetIndex.documents(context, listOf(asset), "样品交接").first()
            assertEquals("第 3 段", hit.unit)
            assertEquals(asset.id, hit.asset.id)
            assertTrue(hit.excerpt.contains("交接"))
            val translated =
                AssetIndex.documents(
                        context,
                        listOf(asset),
                        "prepare a cup and chair before filming",
                    )
                    .first()
            assertEquals("第 2 段", translated.unit)
        } finally {
            store.dao.deleteAsset(asset.id)
            File(asset.indexed).delete()
            file.delete()
        }
    }
}
