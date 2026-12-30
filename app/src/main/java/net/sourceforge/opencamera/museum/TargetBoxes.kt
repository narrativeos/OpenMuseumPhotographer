package net.sourceforge.opencamera.museum

/**
 * 目标检测层纯逻辑（采撷君 js/detect.js 的 Kotlin 移植，可 JVM 单测）。
 * 两大类定案（主人 12-17）：展签/方形件（平面矩形，锁定优先——文字信息
 * 价值高）+ 实物（立体物件，包围盒跟随）。同一 ObjectDetector 出候选，
 * 排序：展签/矩形类在前，其余按 score/面积。
 */

/** 像素坐标矩形（与检测框、预览尺寸同一坐标系）。 */
data class Box(val x: Float, val y: Float, val w: Float, val h: Float) {
    val area: Float get() = w * h
}

/** 一条检测：类别名（小写）、置信分、包围盒。 */
data class Detection(val category: String, val score: Float, val box: Box)

/** 取景引导档位。 */
enum class GuideLevel { NONE, NEAR, BACK, OK }

/** 取景引导判定结果（[boxFeedback] 的返回）。 */
data class GuideFeedback(
    val level: GuideLevel,
    val locked: Boolean,
    val areaFrac: Float,
    val reasons: List<String>,
)

object TargetRanking {

    /**
     * 检出分阈：现场实拍（装框画作/展签）在 0.3–0.35 带常见，调低到 0.22
     * 让「画面中央有明显展品」时能检出（宁多检不空检，选框逻辑仍取最可信者）。
     */
    const val MIN_SCORE = 0.22f

    /** 平面类别（无专属模型，启发式）：book/keyboard 属展签谱系。 */
    private val FLAT_CATEGORIES = setOf("book", "keyboard")
    private val ORGANIC = setOf("person", "cat", "dog")

    /**
     * 展签/方形件判定：平面类别，或 1.25–4 长宽比的规整矩形（人型排除）。
     * 纯函数——与 JS 版 isFlatDetection 同一套标定。
     */
    fun isFlatDetection(detection: Detection?, frameW: Float, frameH: Float): Boolean {
        val cat = detection?.category.orEmpty().lowercase()
        if (cat in FLAT_CATEGORIES) return true
        if (cat in ORGANIC) return false
        val box = detection?.box ?: return false
        if (box.w <= 0f || box.h <= 0f) return false
        val ar = maxOf(box.w / box.h, box.h / box.w)
        val frac = (box.w * box.h) / (frameW * frameH)
        return ar >= 1.25f && ar <= 4f && frac >= 0.04f && frac <= 0.7f
    }

    /**
     * 检测目标排序（默认=博物馆拍摄场景）：面积优先——主展品一定是画面里最大的目标。
     * 展签类优先只在 role="label" 时开启（通过 prioritizeLabels 参数）。
     */
    fun rankTargets(
        detections: List<Detection>?,
        frameW: Float,
        frameH: Float,
        minScore: Float = MIN_SCORE,
        prioritizeLabels: Boolean = false,
    ): List<Detection> {
        val frameArea = frameW * frameH
        val filtered = detections
            .orEmpty()
            .filter { it.score >= minScore && it.box.w > 0f && it.box.h > 0f }
        return if (prioritizeLabels) {
            // 展签模式：展签/矩形类在前，同分取面积大
            filtered.sortedWith(
                compareByDescending<Detection> { isFlatDetection(it, frameW, frameH) }
                    .thenByDescending { it.score }
                    .thenByDescending { it.box.area / frameArea },
            )
        } else {
            // 默认（展品/全景模式）：面积优先
            filtered.sortedWith(
                compareByDescending<Detection> { it.box.area / frameArea }
                    .thenByDescending { it.score }
            )
        }
    }

    /**
     * 从检测框集合选最大/最可信目标：面积优先（博物馆场景主展品一定是画面里最大的），
     * 面积相近（差<20%）时取 score 高者。这修正了原「score 优先」导致小书脊/小物件
     * 抢过大幅画作的真机问题。
     */
    fun pickBestBox(
        detections: List<Detection>?,
        minScore: Float = MIN_SCORE,
    ): Box? {
        val scored = detections.orEmpty()
            .filter { it.score >= minScore && it.box.w > 0f && it.box.h > 0f }
            .sortedWith(compareByDescending<Detection> { it.box.area })
        if (scored.isEmpty()) return null
        // 最大者如果 score 远低于次大者（<0.5倍），可能是误检；取 score 最高的
        val largest = scored.first()
        val maxScored = scored.maxByOrNull { it.score }
        if (maxScored != null && maxScored.score > largest.score * 2f && maxScored !== largest) {
            return maxScored.box
        }
        return largest.box
    }

    /** 手动兜底框：无检测（暗光/反光挡住）时以中央 60% 区域当检测区。 */
    fun fallbackBox(frameW: Float, frameH: Float): Box =
        Box(frameW * 0.2f, frameH * 0.2f, frameW * 0.6f, frameH * 0.6f)

    /**
     * 锁定框平滑：锁定框=目标的影子——帧间 EMA 防抖跟随，目标移动框跟着走，
     * 不悬空不跳。prev 空取 next；next 空保持 prev（丢失 2 拍宽限在调用方计）。
     */
    fun smoothBox(prev: Box?, next: Box?, alpha: Float = 0.45f): Box? {
        if (prev == null) return next
        if (next == null) return prev
        fun mix(a: Float, b: Float) = a + (b - a) * alpha
        return Box(
            x = mix(prev.x, next.x), y = mix(prev.y, next.y),
            w = mix(prev.w, next.w), h = mix(prev.h, next.h),
        )
    }

    /**
     * 取景引导判定（纯函数）。检出并锁定 → locked=true（绿框+角标+「已锁定」
     * 文案）；未检出 → locked=false，引导框退回中央固定参考位（[fallbackBox]）。
     */
    fun boxFeedback(
        box: Box?,
        frameW: Float,
        frameH: Float,
        minAreaFrac: Float = 0.18f,
        maxAreaFrac: Float = 0.92f,
        edgeMargin: Float = 0.03f,
    ): GuideFeedback {
        if (box == null) {
            return GuideFeedback(
                GuideLevel.NONE, locked = false, areaFrac = 0f,
                reasons = listOf("未检出目标——把展签/展品置于画面中央"),
            )
        }
        val areaFrac = minOf(1f, box.area / (frameW * frameH))
        val reasons = mutableListOf<String>()
        var level = GuideLevel.OK
        if (areaFrac < minAreaFrac) {
            level = GuideLevel.NEAR
            reasons += "目标太小——近点（1–2 米内）"
        } else if (areaFrac > maxAreaFrac) {
            level = GuideLevel.BACK
            reasons += "顶满画面——退点"
        } else if (
            box.x < frameW * edgeMargin || box.y < frameH * edgeMargin ||
            box.x + box.w > frameW * (1f - edgeMargin) || box.y + box.h > frameH * (1f - edgeMargin)
        ) {
            level = GuideLevel.BACK
            reasons += "贴边了——退半步，留点余量"
        }
        return GuideFeedback(
            level, locked = true,
            areaFrac = kotlin.math.round(areaFrac * 100f) / 100f,
            reasons = reasons,
        )
    }
}