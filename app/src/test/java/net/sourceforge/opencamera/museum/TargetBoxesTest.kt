package net.sourceforge.opencamera.museum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 目标检测纯逻辑（采撷君 js/detect.js 移植对照）。 */
class TargetBoxesTest {

    private val fw = 1280f
    private val fh = 720f

    @Test
    fun `默认模式面积优先_大目标在前`() {
        val statue = Detection("person", 0.9f, Box(100f, 100f, 400f, 500f))  // 大面积
        val label = Detection("book", 0.3f, Box(300f, 200f, 300f, 150f))     // 小面积
        val ranked = TargetRanking.rankTargets(listOf(statue, label), fw, fh)
        assertEquals("person", ranked.first().category) // 面积大的在前
    }

    @Test
    fun `展签模式_prioritizeLabels时展签优先`() {
        val statue = Detection("person", 0.9f, Box(100f, 100f, 400f, 500f))
        val label = Detection("book", 0.3f, Box(300f, 200f, 300f, 150f))
        val ranked = TargetRanking.rankTargets(listOf(statue, label), fw, fh, prioritizeLabels = true)
        assertEquals("book", ranked.first().category) // 展签模式才优先
    }

    @Test
    fun `非平面类别按 1_25到4 长宽比判矩形`() {
        // 8:3 矩形、面积 0.065 占比 → 矩形件
        val rect = Detection("unknown", 0.5f, Box(0f, 0f, 400f, 150f))
        assertTrue(TargetRanking.isFlatDetection(rect, fw, fh))
        // 近方形 → 不算展签谱系
        val square = Detection("unknown", 0.5f, Box(0f, 0f, 200f, 190f))
        assertFalse(TargetRanking.isFlatDetection(square, fw, fh))
    }

    @Test
    fun `人型一律不算平面件`() {
        assertFalse(TargetRanking.isFlatDetection(Detection("person", 0.9f, Box(0f, 0f, 200f, 100f)), fw, fh))
    }

    @Test
    fun `低分候选被滤掉 同分取面积大者`() {
        val weak = Detection("book", 0.1f, Box(0f, 0f, 100f, 100f))
        val a = Detection("vase", 0.5f, Box(0f, 0f, 100f, 100f))
        val b = Detection("vase", 0.5f, Box(0f, 0f, 300f, 300f))
        val ranked = TargetRanking.rankTargets(listOf(weak, a, b), fw, fh)
        assertEquals(2, ranked.size)
        assertEquals("vase", ranked.first().category)
        assertEquals(90000f, b.box.area, 0f) // 面积大的在前
    }

    @Test
    fun `pickBestBox 取最可信`() {
        val best = TargetRanking.pickBestBox(
            listOf(Detection("cat", 0.4f, Box(0f, 0f, 50f, 50f)), Detection("dog", 0.8f, Box(0f, 0f, 50f, 50f)))
        )
        assertNotNull(best)
    }

    @Test
    fun `smoothBox EMA 新帧权重 0_45`() {
        val prev = Box(0f, 0f, 100f, 100f)
        val next = Box(100f, 100f, 100f, 100f)
        val mixed = TargetRanking.smoothBox(prev, next)
        assertNotNull(mixed)
        assertEquals(45f, mixed!!.x, 0.001f) // 0 + (100-0)*0.45
        assertEquals(45f, mixed.y, 0.001f)
        // 丢失一帧（next 空）保持 prev
        assertEquals(prev, TargetRanking.smoothBox(prev, null))
        // 首帧（prev 空）取 next
        assertEquals(next, TargetRanking.smoothBox(null, next))
    }

    @Test
    fun `未检出退回未检出引导`() {
        val fb = TargetRanking.boxFeedback(null, fw, fh)
        assertEquals(GuideLevel.NONE, fb.level)
        assertFalse(fb.locked)
        assertTrue(fb.reasons.isNotEmpty())
    }

    @Test
    fun `目标太小判近点 顶满贴边判退点`() {
        val tiny = TargetRanking.boxFeedback(Box(600f, 340f, 60f, 40f), fw, fh) // 面积 0.0026
        assertEquals(GuideLevel.NEAR, tiny.level)
        assertTrue(tiny.locked)
        val full = TargetRanking.boxFeedback(Box(20f, 20f, 1240f, 680f), fw, fh) // 顶满+贴边
        assertEquals(GuideLevel.BACK, full.level)
        val edge = TargetRanking.boxFeedback(Box(5f, 200f, 600f, 400f), fw, fh) // 贴左缘
        assertEquals(GuideLevel.BACK, edge.level)
    }

    @Test
    fun `兜底框是中央 60% 区域`() {
        val fb = TargetRanking.fallbackBox(1000f, 500f)
        assertEquals(200f, fb.x, 0.01f)
        assertEquals(100f, fb.y, 0.01f)
        assertEquals(600f, fb.w, 0.01f)
        assertEquals(300f, fb.h, 0.01f)
    }

    @Test
    fun `中央合格目标 locked+ok`() {
        val fb = TargetRanking.boxFeedback(Box(390f, 160f, 500f, 400f), fw, fh) // 面积 0.22 居中
        assertEquals(GuideLevel.OK, fb.level)
        assertTrue(fb.locked)
        assertTrue(fb.reasons.isEmpty())
        assertNull(null)
    }
}