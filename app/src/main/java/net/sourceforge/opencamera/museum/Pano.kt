package net.sourceforge.opencamera.museum

/**
 * 间级轻量路线 v0（采撷君 283 件 js/pano.js 的 Kotlin 移植，纯逻辑可单测）。
 * 全景防漏：
 * 路A 主：手机自带全景模式机内拼接（零代码），相册导入挂台账房间条目；
 * 路B 兜底：引导连拍帧序列（不拼图，帧序列即参照，对照按帧跑）。
 */

object PanoPlanner {

    /** 间级指路文案（主人 12-17 定案，真机验收「指路可见」对的就是这句）。 */
    const val PANO_GUIDE = "站展厅中央、缓转 360°、高度到胸口、上下各一圈更好"

    /** 全景判定比例线：长短边比 ≥2.5 才算全景（手机 360° 拼接横幅/竖接）。 */
    const val PANO_ASPECT = 2.5f

    /** 一张照片的入库元数据（对应采撷君 store 的 meta）。 */
    @kotlinx.serialization.Serializable
    data class PhotoMeta(
        val kind: String? = null,   // "pano" = 间级全景
        val hall: String? = null,   // 全景挂的展厅
        val burst: Boolean = false, // 连拍件（路B 帧参照）
        val itemId: String? = null, // 连拍件挂的台账条目
    )

    /** 全景缺席检测的三向清单。 */
    data class PanoGaps(
        val rooms: List<String>,
        val missingPano: List<String>,  // 台账有而全景无——间级要补拍
        val framesOnly: List<String>,   // 有帧参照（路B 连拍件）但未拍全景——已兜底覆盖
        val orphanPano: List<String>,   // 全景有而台账无——台账缺条目
    )

    /** 全景判定：长短边比 ≥ PANO_ASPECT 算 pano，否则 frame（0 边按 frame）。 */
    fun classifyPano(w: Int, h: Int): String {
        if (w <= 0 || h <= 0) return "frame"
        val r = maxOf(w, h).toFloat() / minOf(w, h)
        return if (r >= PANO_ASPECT) "pano" else "frame"
    }

    /**
     * 缺席检测双向（防漏空间版）：
     * - missingPano：台账有而全景无——间级要补拍
     * - framesOnly：有帧参照但未拍全景——已兜底覆盖
     * - orphanPano：全景有而台账无——台账缺条目
     * [metas] 来自照片库清单（photos 记录带 meta）。纯函数可测。
     */
    fun panoGaps(ledger: Ledger, metas: List<PhotoMeta>): PanoGaps {
        val items = ledger.items
        val rooms = items.map { it.hall }.filter { it.isNotEmpty() }.distinct()
        val byId = items.associateBy { it.id }
        val panoRooms = linkedSetOf<String>()
        val frameRooms = linkedSetOf<String>()
        for (rec in metas) {
            if (rec.kind == "pano" && !rec.hall.isNullOrEmpty()) {
                panoRooms += rec.hall
            } else if (rec.burst && rec.itemId != null && byId.containsKey(rec.itemId)) {
                frameRooms += byId[rec.itemId]!!.hall
            }
        }
        return PanoGaps(
            rooms = rooms,
            missingPano = rooms.filter { it !in panoRooms },
            framesOnly = rooms.filter { it !in panoRooms && it in frameRooms },
            orphanPano = panoRooms.filter { it !in rooms },
        )
    }
}