package net.sourceforge.opencamera.museum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 三指标纯计算（采撷君 js/metrics.js 移植对照）。 */
class MetricsTest {

    private fun solid(w: Int, h: Int, v: Int): IntArray = IntArray(w * h) { v }

    @Test
    fun `拉普拉斯方差 纯灰面为零 棋盘有响应`() {
        assertEquals(0f, Metrics.laplacianVariance(solid(10, 10, 128), 10, 10), 0.001f)
        val checker = IntArray(10 * 10) { i ->
            val x = i % 10; val y = i / 10
            if ((x + y) % 2 == 0) 200 else 50
        }
        assertTrue(Metrics.laplacianVariance(checker, 10, 10) > 0f)
        // 尺寸太小直接 0
        assertEquals(0f, Metrics.laplacianVariance(IntArray(4), 2, 2), 0.001f)
    }

    @Test
    fun `曝光统计 过欠占比`() {
        val gray = IntArray(100) { if (it < 30) 250 else if (it < 50) 5 else 128 }
        val stats = Metrics.exposureStats(gray)
        assertEquals(0.30f, stats.overRatio, 0.001f)
        assertEquals(0.20f, stats.underRatio, 0.001f)
    }

    @Test
    fun `高光占比按阈计`() {
        val gray = IntArray(100) { if (it < 10) 252 else 200 }
        assertEquals(0.10f, Metrics.highlightRatio(gray), 0.001f)
    }

    @Test
    fun `ARGB 转灰度 用 299_587_114 加权`() {
        // 0xFF808080 灰
        val pixels = intArrayOf(0xFF808080.toInt())
        val gray = Metrics.grayFromRGBA(pixels, 1, 1)
        assertEquals(128, gray[0])
    }

    @Test
    fun `裁剪 越界夹到图内`() {
        val gray = IntArray(4 * 4) { it }
        val region = Metrics.cropGray(gray, 4, 4, Box(-2f, -2f, 100f, 100f))
        assertEquals(4, region.width)
        assertEquals(4, region.height)
        assertEquals(0, region.gray[0])
    }

    @Test
    fun `运动分 同帧为零 异帧为正 尺寸不合返回 null`() {
        val a = IntArray(100) { 100 }
        assertEquals(0f, Metrics.motionScore(a, a)!!, 0.001f)
        val b = IntArray(100) { 110 }
        assertEquals(10f, Metrics.motionScore(a, b)!!, 0.001f)
        assertNull(Metrics.motionScore(a, IntArray(50)))
        assertNull(Metrics.motionScore(null, a))
    }

    @Test
    fun `evaluate 全合格 pass 为真`() {
        // 渐变面：拉普拉斯零响应会挂清晰度——用棋盘+中间调
        val w = 20; val h = 20
        val checker = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if ((x + y) % 2 == 0) 140 else 120
        }
        val ev = Metrics.evaluate(checker, w, h, null, Thresholds(sharpMin = 1f))
        assertTrue(ev.sharpnessPass)
        assertEquals(Exposure.OK, ev.exposure)
        assertTrue(ev.glarePass)
        assertTrue(ev.pass)
        assertTrue(ev.reasons.isEmpty())
    }

    @Test
    fun `evaluate 糊+过曝 给重拍理由`() {
        val gray = solid(20, 20, 250) // 纯白：零锐度、全过曝、全高光
        val ev = Metrics.evaluate(gray, 20, 20, null)
        assertTrue(!ev.sharpnessPass)
        assertEquals(Exposure.OVER, ev.exposure)
        assertTrue(!ev.glarePass)
        assertTrue(ev.reasons.size >= 2)
    }

    @Test
    fun `角色阈值 label 最严`() {
        val label = Metrics.thresholdsForRole("label")
        val overview = Metrics.thresholdsForRole("overview")
        val artwork = Metrics.thresholdsForRole("artwork")
        assertTrue(label.sharpMin > artwork.sharpMin)
        assertTrue(label.highlightRatioMax < artwork.highlightRatioMax)
        assertTrue(overview.overExposureRatio < artwork.overExposureRatio)
        assertEquals(artwork, Metrics.thresholdsForRole(null))
    }
}