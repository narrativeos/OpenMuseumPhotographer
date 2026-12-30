package net.sourceforge.opencamera.museum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 台账纯逻辑（采撷君 js/ledger.js 移植对照）。 */
class LedgerTest {

    private fun item(id: String, hall: String, name: String, shelf: String = "") =
        LedgerItem(id = id, hall = hall, name = name, shelf = shelf)

    @Test
    fun `角色齐了才已采 overview加label`() {
        val ledger = Ledger(items = mutableListOf(item("a1", "青铜厅", "青铜爵")))
        val it = ledger.items[0]
        assertTrue(LedgerLogic.rolesMissing(it).size == 2)
        assertEquals("overview", LedgerLogic.recommendedRole(it))
        LedgerLogic.markCaptured(ledger, "a1", "p1", "overview", "t1")
        assertEquals("artwork", LedgerLogic.recommendedRole(it)) // 引导序下一角色
        LedgerLogic.markCaptured(ledger, "a1", "p2", "label", "t2")
        // 最低角色齐（overview+label）→ 已采；可选的 artwork 没拍，引导仍指它
        assertEquals(LedgerStatus.CAPTURED, it.status)
        assertEquals("artwork", LedgerLogic.recommendedRole(it))
        LedgerLogic.markCaptured(ledger, "a1", "p3", "artwork", "t3")
        assertNull(LedgerLogic.recommendedRole(it)) // 三角色全齐才算完
    }

    @Test
    fun `OCR 匹配台账名 高置信自动挂`() {
        val ledger = Ledger(items = mutableListOf(item("a1", "书画厅", "千里江山图")))
        val m = LedgerLogic.matchLedgerItem(ledger, categoryName = "person", ocrText = "北宋 王希孟 千里江山图")
        assertEquals(MatchConfidence.HIGH, m.confidence)
        assertEquals("ocr", m.how)
        assertEquals("a1", m.item?.id)
    }

    @Test
    fun `类别沾边 低置信提示确认不静默猜`() {
        val ledger = Ledger(items = mutableListOf(item("a1", "青铜厅", "青铜爵")))
        val m = LedgerLogic.matchLedgerItem(ledger, categoryName = "wine glass")
        assertEquals(MatchConfidence.NONE, m.confidence) // 词面不沾
        // 展厅名词面沾边（≥3 字且为厅名子串）→ 低置信
        val m2 = LedgerLogic.matchLedgerItem(ledger, categoryName = "青铜厅")
        assertEquals(MatchConfidence.LOW, m2.confidence)
        assertEquals("category", m2.how)
    }

    @Test
    fun `未命中 指路下一件`() {
        val ledger = Ledger(items = mutableListOf(item("a1", "青铜厅", "青铜爵")))
        val m = LedgerLogic.matchLedgerItem(ledger, categoryName = "banana", ocrText = "")
        assertEquals(MatchConfidence.NONE, m.confidence)
        assertNull(m.item)
    }

    @Test
    fun `OCR 前四字截断也能中`() {
        val ledger = Ledger(items = mutableListOf(item("a1", "厅", "长文件名展品名称超长")))
        val m = LedgerLogic.matchLedgerItem(ledger, ocrText = "长文件名 说明")
        assertEquals(MatchConfidence.HIGH, m.confidence)
    }

    @Test
    fun `指路下一件按厅排序 清零有文案`() {
        val ledger = Ledger(items = mutableListOf(
            item("b", "乙厅", "乙展品"), item("a", "甲厅", "甲展品"),
        ))
        LedgerLogic.sortItems(ledger)
        assertEquals("a", LedgerLogic.nextItem(ledger)?.id)
        assertTrue(LedgerLogic.nextDirection(ledger).contains("甲厅"))
        LedgerLogic.markCaptured(ledger, "a", "p", "label", "t")
        LedgerLogic.markCaptured(ledger, "a", "p", "overview", "t")
        LedgerLogic.markCaptured(ledger, "b", "p", "label", "t")
        LedgerLogic.markCaptured(ledger, "b", "p", "overview", "t")
        assertTrue(LedgerLogic.ledgerCleared(ledger))
        assertTrue(LedgerLogic.nextDirection(ledger).contains("清零"))
    }

    @Test
    fun `出厅报缺 计数`() {
        val ledger = Ledger(items = mutableListOf(item("a", "厅", "A"), item("b", "厅", "B")))
        assertEquals(2, LedgerLogic.uncollected(ledger).size)
        val counts = LedgerLogic.counts(ledger)
        assertEquals(2, counts.total)
        assertEquals(2, counts.byStatus[LedgerStatus.UNCAPTURED])
    }
}