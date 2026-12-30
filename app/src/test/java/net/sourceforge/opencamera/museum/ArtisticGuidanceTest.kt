package net.sourceforge.opencamera.museum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 桂昊雯三支柱建议逻辑（285 首片：进 agent 快门决策层）。 */
class ArtisticGuidanceTest {

    @Test
    fun `宁欠勿曝——曝光过得去也默认微负偏`() {
        val advice = ArtisticGuidance.advise(ArtScene())
        assertEquals(-0.3f, advice.exposureCompensationEv, 0.001f)
        assertTrue(advice.reasons.any { it.contains("宁欠勿曝") })
    }

    @Test
    fun `反光不合格或过曝——重手压负补偿`() {
        val glare = ArtisticGuidance.advise(ArtScene(glarePass = false, highlightRatio = 0.30f))
        assertEquals(-0.7f, glare.exposureCompensationEv, 0.001f)
        val over = ArtisticGuidance.advise(ArtScene(exposure = Exposure.OVER, overRatio = 0.4f))
        assertEquals(-0.7f, over.exposureCompensationEv, 0.001f)
    }

    @Test
    fun `欠曝分档提亮——守住过曝界`() {
        val mild = ArtisticGuidance.advise(ArtScene(exposure = Exposure.UNDER, underRatio = 0.30f))
        assertEquals(0.3f, mild.exposureCompensationEv, 0.001f)
        val deep = ArtisticGuidance.advise(ArtScene(exposure = Exposure.UNDER, underRatio = 0.60f))
        assertEquals(0.7f, deep.exposureCompensationEv, 0.001f)
        assertTrue(deep.reasons.any { it.contains("守过曝界") || it.contains("过曝") })
    }

    @Test
    fun `反光——非常规视角加长焦虚化`() {
        val advice = ArtisticGuidance.advise(ArtScene(glarePass = false, highlightRatio = 0.30f))
        assertNotNull(advice.angleAdvice)
        assertTrue(advice.angleAdvice!!.contains("视角") || advice.angleAdvice!!.contains("侧"))
        // 高光成片 → 长焦建议跟进
        assertNotNull(advice.focalAdvice)
        assertTrue(advice.focalAdvice!!.contains("长焦"))
        assertTrue(advice.reasons.any { it.contains("展柜") || it.contains("反光") })
    }

    @Test
    fun `反光不成片——只给视角建议不给长焦`() {
        val advice = ArtisticGuidance.advise(ArtScene(glarePass = false, highlightRatio = 0.10f))
        assertNotNull(advice.angleAdvice)
        assertNull(advice.focalAdvice)
    }

    @Test
    fun `贴边——退半步斜侧`() {
        val advice = ArtisticGuidance.advise(ArtScene(edgeHugging = true))
        assertNotNull(advice.angleAdvice)
        assertTrue(advice.angleAdvice!!.contains("退半步") || advice.angleAdvice!!.contains("斜侧"))
    }

    @Test
    fun `展柜里不用闪光`() {
        val advice = ArtisticGuidance.advise(ArtScene(flashOn = true))
        assertNotNull(advice.angleAdvice)
        assertTrue(advice.angleAdvice!!.contains("闪光"))
        assertTrue(advice.reasons.any { it.contains("闪光") || it.contains("闪") })
    }

    @Test
    fun `先读再拍——功课清单恒在且分品类`() {
        val base = ArtisticGuidance.advise(ArtScene(lockedCategory = ""))
        // 未锁定：只有通用功课+构图，不谈灵魂角度（目标都没定）
        assertEquals(2, base.preShootChecklist.size)
        assertTrue(base.preShootChecklist.any { it.contains("功课") })
        assertTrue(base.preShootChecklist.any { it.contains("构图") })
        assertTrue(base.preShootChecklist.none { it.contains("灵魂角度") })

        val label = ArtisticGuidance.advise(ArtScene(lockedCategory = "label"))
        assertEquals(3, label.preShootChecklist.size)
        assertTrue(label.preShootChecklist.any { it.contains("展签") || it.contains("文字") })

        val artwork = ArtisticGuidance.advise(ArtScene(lockedCategory = "vase"))
        assertEquals(3, artwork.preShootChecklist.size)
        assertTrue(artwork.preShootChecklist.any { it.contains("平视") || it.contains("斜侧") })
    }

    @Test
    fun `一行式建议可读`() {
        val line = ArtisticGuidance.renderLine(
            ArtisticGuidance.advise(ArtScene(glarePass = false, highlightRatio = 0.3f, lockedCategory = "vase")),
        )
        assertTrue(line.startsWith("三支柱："))
        assertTrue(line.contains("-0.7EV"))
        assertTrue(line.contains("换视角") || line.contains("视角"))
        assertTrue(line.contains("长焦虚化"))
        assertTrue(line.contains("先读再拍"))
    }
}