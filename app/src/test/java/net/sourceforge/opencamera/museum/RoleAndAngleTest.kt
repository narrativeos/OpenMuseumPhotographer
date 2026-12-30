package net.sourceforge.opencamera.museum

import org.junit.Assert.assertEquals
import org.junit.Test

/** 474 交互重设计的纯逻辑对照：角色标签 + 多角度补拍备注。 */
class RoleAndAngleTest {

    @Test
    fun `角色标签 引导序三角色加完成态`() {
        assertEquals("① 全景大图", LedgerLogic.roleGuideText("overview"))
        assertEquals("② 展品本体", LedgerLogic.roleGuideText("artwork"))
        assertEquals("③ 台签/展签", LedgerLogic.roleGuideText("label"))
        assertEquals("✓ 已完成", LedgerLogic.roleGuideText(null))
    }

    @Test
    fun `角色标签跟 recommendedRole 走 全程不空转`() {
        val it = LedgerItem(id = "a1", name = "青铜爵")
        val ledger = Ledger(items = mutableListOf(it))
        assertEquals("① 全景大图", LedgerLogic.roleGuideText(LedgerLogic.recommendedRole(it)))
        LedgerLogic.markCaptured(ledger, "a1", "p1", "overview", "t1")
        assertEquals("② 展品本体", LedgerLogic.roleGuideText(LedgerLogic.recommendedRole(it)))
        LedgerLogic.markCaptured(ledger, "a1", "p2", "label", "t2")
        LedgerLogic.markCaptured(ledger, "a1", "p3", "artwork", "t3")
        assertEquals("✓ 已完成", LedgerLogic.roleGuideText(LedgerLogic.recommendedRole(it)))
    }

    @Test
    fun `多角度备注 首拍空 高光补拍标侧转 其余标序号`() {
        assertEquals("", MultiAngle.angleNote(0, false))
        assertEquals("", MultiAngle.angleNote(0, true))
        assertEquals("补拍·侧转15°~30°", MultiAngle.angleNote(1, true))
        assertEquals("补拍·多角度#2", MultiAngle.angleNote(1, false))
        assertEquals("补拍·多角度#3", MultiAngle.angleNote(2, false))
    }
}