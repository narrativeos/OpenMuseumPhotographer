package net.sourceforge.opencamera.museum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 间级全景纯逻辑（采撷君 283 件 js/pano.js 移植对照）。 */
class PanoTest {

    @Test
    fun `指路文案是主人定案那句`() {
        assertEquals("站展厅中央、缓转 360°、高度到胸口、上下各一圈更好", PanoPlanner.PANO_GUIDE)
    }

    @Test
    fun `长短边比 2_5 分界`() {
        assertEquals("frame", PanoPlanner.classifyPano(1280, 720))  // 1.78
        assertEquals("pano", PanoPlanner.classifyPano(3600, 1200)) // 3.0
        assertEquals("pano", PanoPlanner.classifyPano(2500, 1000)) // 恰好 2.5 算全景
        assertEquals("frame", PanoPlanner.classifyPano(2499, 1000))
        assertEquals("pano", PanoPlanner.classifyPano(1200, 3600)) // 竖接
        assertEquals("frame", PanoPlanner.classifyPano(0, 100))    // 零边兜底
    }

    @Test
    fun `缺席三向 补拍_兜底_孤儿`() {
        val ledger = Ledger(items = mutableListOf(
            LedgerItem(id = "a1", hall = "青铜厅", name = "爵"),
            LedgerItem(id = "a2", hall = "书画厅", name = "轴"),
            LedgerItem(id = "a3", hall = "玉器厅", name = "璧"),
        ))
        val metas = listOf(
            PanoPlanner.PhotoMeta(kind = "pano", hall = "青铜厅"),           // 有全景
            PanoPlanner.PhotoMeta(kind = "pano", hall = "瓷器厅"),           // 孤儿：台账无此厅
            PanoPlanner.PhotoMeta(burst = true, itemId = "a2"),              // 书画厅连拍帧兜底
        )
        val gaps = PanoPlanner.panoGaps(ledger, metas)
        assertEquals(listOf("青铜厅", "书画厅", "玉器厅"), gaps.rooms)
        // 采撷君同款：missingPano 含所有无全景的厅，framesOnly 是其中已兜底子集
        assertEquals(listOf("书画厅", "玉器厅"), gaps.missingPano)
        assertEquals(listOf("书画厅"), gaps.framesOnly)    // 已兜底
        assertEquals(listOf("瓷器厅"), gaps.orphanPano)    // 台账缺条目
    }

    @Test
    fun `空台账空清单`() {
        val gaps = PanoPlanner.panoGaps(Ledger(), emptyList())
        assertTrue(gaps.rooms.isEmpty())
        assertTrue(gaps.missingPano.isEmpty())
        assertTrue(gaps.framesOnly.isEmpty())
        assertTrue(gaps.orphanPano.isEmpty())
    }

    @Test
    fun `连拍帧挂不存在的条目不算数`() {
        val ledger = Ledger(items = mutableListOf(LedgerItem(id = "a1", hall = "青铜厅", name = "爵")))
        val gaps = PanoPlanner.panoGaps(ledger, listOf(PanoPlanner.PhotoMeta(burst = true, itemId = "ghost")))
        assertTrue(gaps.framesOnly.isEmpty())
        assertEquals(listOf("青铜厅"), gaps.missingPano)
    }
}