package net.sourceforge.opencamera.museum

import kotlinx.serialization.Serializable
import java.text.Collator
import java.util.Locale

/**
 * 台账层纯逻辑（采撷君 js/ledger.js 的 Kotlin 移植，可 JVM 单测）。
 * 防漏的地基：每件展品有 状态 未采/已采/已复核；出厅前报缺；台账清零才算采完。
 */

object LedgerStatus {
    const val UNCAPTURED = "未采"
    const val CAPTURED = "已采"
    const val REVIEWED = "已复核"
    val ORDER = listOf(UNCAPTURED, CAPTURED, REVIEWED)
}

object LedgerRoles {
    /** 一件多张：拍法角色。引导序 全景→本体→台签。 */
    val ALL = listOf("overview", "artwork", "label")
    val LABELS = mapOf(
        "overview" to "① 全景大图（整件带环境）",
        "artwork" to "② 展品本体",
        "label" to "③ 台签/展签",
    )
    val REQUIRED = listOf("overview", "label")
}

@Serializable
data class PhotoRecord(
    val id: String,
    val role: String = "artwork",
    val ts: String = "",
)

@Serializable
data class LedgerItem(
    val id: String,
    val hall: String = "未分配",
    val name: String,
    val shelf: String = "",
    var status: String = LedgerStatus.UNCAPTURED,
    val photos: MutableList<PhotoRecord> = mutableListOf(),
    var capturedAt: String = "",
    val ocrText: String = "",
)

@Serializable
data class Ledger(
    val museum: String = "",
    val items: MutableList<LedgerItem> = mutableListOf(),
)

/** 检测→台账匹配的三档置信。 */
enum class MatchConfidence { HIGH, LOW, NONE }

data class LedgerMatch(
    val item: LedgerItem?,
    val confidence: MatchConfidence,
    val how: String,
)

object LedgerLogic {

    fun hasRole(item: LedgerItem, role: String): Boolean = item.photos.any { it.role == role }

    fun rolesMissing(item: LedgerItem, list: List<String> = LedgerRoles.REQUIRED): List<String> =
        list.filter { !hasRole(item, it) }

    /** 引导序的下一角色（含可选项；null=全部角色齐了）。 */
    fun recommendedRole(item: LedgerItem): String? {
        for (r in LedgerRoles.ALL) if (!hasRole(item, r)) return r
        return null
    }

    /**
     * 角色 → 提示带标签文案（474 角色选择态可视化）。
     * [role] 来自 [recommendedRole]：null = 全部角色齐了；未匹配到台账条目时调用方不给标签。
     */
    fun roleGuideText(role: String?): String = when (role) {
        "overview" -> "① 全景大图"
        "artwork" -> "② 展品本体"
        "label" -> "③ 台签/展签"
        null -> "✓ 已完成"
        else -> ""
    }

    /**
     * 检测→台账匹配（识别入口）：检测类别 + 展签 OCR 文字 → 三档：
     * - HIGH：展签文字含台账名（文字匹配最准，自动挂）
     * - LOW：类别词面沾边台账名/展厅（提示确认，不静默猜）
     * - NONE：未命中（指路下一件 + 手选入口）
     */
    fun matchLedgerItem(
        ledger: Ledger,
        categoryName: String = "",
        ocrText: String = "",
    ): LedgerMatch {
        val norm = { s: String -> s.lowercase().replace(Regex("[\\s·\\-—：:]"), "") }
        val ocr = norm(ocrText)
        if (ocr.length >= 2) {
            for (it in ledger.items) {
                val n = norm(it.name)
                if (n.length >= 2 && (ocr.contains(n) || (n.length >= 4 && ocr.contains(n.take(4))))) {
                    return LedgerMatch(it, MatchConfidence.HIGH, "ocr")
                }
            }
        }
        val cat = norm(categoryName)
        if (cat.length >= 3) {
            for (it in ledger.items) {
                val n = norm(it.name)
                val h = norm(it.hall)
                if ((n.length >= 3 && (n.contains(cat) || cat.contains(n.take(3)))) ||
                    (h.length >= 2 && h.contains(cat))
                ) {
                    return LedgerMatch(it, MatchConfidence.LOW, "category")
                }
            }
        }
        return LedgerMatch(null, MatchConfidence.NONE, "")
    }

    private val collator: Collator by lazy { Collator.getInstance(Locale.CHINESE) }

    private fun itemOrder(a: LedgerItem, b: LedgerItem): Int {
        val byHall = collator.compare(a.hall, b.hall)
        if (byHall != 0) return byHall
        val byShelf = collator.compare(a.shelf, b.shelf)
        if (byShelf != 0) return byShelf
        return a.id.compareTo(b.id)
    }

    /** 排序：厅→展品牌号→编号（中文按拼音习惯）。 */
    fun sortItems(ledger: Ledger) {
        ledger.items.sortWith(::itemOrder)
    }

    /** 出厅报缺：所有未采清单。 */
    fun uncollected(ledger: Ledger): List<LedgerItem> =
        ledger.items.filter { it.status == LedgerStatus.UNCAPTURED }

    data class Counts(val total: Int, val byStatus: Map<String, Int>)

    fun counts(ledger: Ledger): Counts =
        Counts(ledger.items.size, ledger.items.groupingBy { it.status }.eachCount())

    /** 台账清零判定：无未采即清零。 */
    fun ledgerCleared(ledger: Ledger): Boolean = uncollected(ledger).isEmpty()

    /** 指路下一件：按 厅→展品牌号 排序后第一件未采。null = 已清零。 */
    fun nextItem(ledger: Ledger): LedgerItem? = uncollected(ledger).sortedWith(::itemOrder).firstOrNull()

    /** 下一件指路文案（屏上直接指路用）。 */
    fun nextDirection(ledger: Ledger): String {
        val it = nextItem(ledger) ?: return "✅ 台账清零——全部采完，出厅报缺核对后离场。"
        val shelf = if (it.shelf.isNotEmpty()) "（${it.shelf}）" else ""
        return "➜ 下一件：${it.hall} ${it.name}$shelf [${it.id}]"
    }

    /**
     * 即拍即存落账：挂一张角色照片。最低角色齐（overview+label）才置已采。
     * 返回落账后的条目。role 缺省 artwork。
     */
    fun markCaptured(
        ledger: Ledger,
        id: String,
        photoId: String,
        role: String = "artwork",
        at: String,
    ): LedgerItem {
        val it = ledger.items.firstOrNull { x -> x.id == id }
            ?: error("no item: $id")
        it.photos += PhotoRecord(photoId, role, at)
        if (it.capturedAt.isEmpty()) it.capturedAt = at
        if (rolesMissing(it).isEmpty()) it.status = LedgerStatus.CAPTURED
        return it
    }
}