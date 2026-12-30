package net.sourceforge.opencamera.museum

/**
 * 艺术向拍摄建议（桂昊雯三支柱进 agent 快门决策层，285 首片）。
 * 桂昊雯＝「给国宝打光」的文物摄影师（视觉中国签约、《中国最美国宝全书》
 * 摄影指导），公开访谈提炼的决策规则：
 *
 * ① 素描光影 → 曝光补偿：博物馆展厅自然光弱、文物死角暗，明暗处理特别
 *    重要；素描光影认知服务构图与后期。宁欠勿曝——高光/暗部质感优先于
 *    整体亮度，存疑时往负补偿走。
 * ② 规避展柜反光 → 视角+焦距：非常规视角（平视/仰视/俯视/斜侧逐个扫，
 *    银镂空竹鸟纹碗一件 200 多张）、长焦虚化把反光挤出画、物理遮挡断
 *    反射光路、展柜里不用闪光（直闪只在玻璃上留一片白）。
 * ③ 先读再拍 → 拍前研究：拍摄前做功课，搜好作品反复解构、揣摩拍摄者
 *    心境与巧思；静下心「慢一点」观察，找灵魂角度。
 *
 * 纯函数可 JVM 单测：输入现场指标（[ArtScene]），输出建议（[ArtAdvice]）。
 */

/** 建议生成所需的现场事实（全部来自三指标 HUD + 检测锁定 + 相机状态）。 */
data class ArtScene(
    val exposure: Exposure = Exposure.OK,
    val overRatio: Float = 0f,
    val underRatio: Float = 0f,
    val glarePass: Boolean = true,
    val highlightRatio: Float = 0f,
    /** 锁定框贴边（boxFeedback 的「贴边了」判定）。 */
    val edgeHugging: Boolean = false,
    /** 锁定目标类别（小写；空 = 未锁定）。 */
    val lockedCategory: String = "",
    val flashOn: Boolean = false,
)

/** 三支柱建议。曝光补偿单位 EV（经 CameraX 补偿档位下发）。 */
data class ArtAdvice(
    val exposureCompensationEv: Float,
    /** 视角/走位建议（② 反光与贴边），null = 无可给。 */
    val angleAdvice: String? = null,
    /** 焦距建议（② 长焦虚化），null = 无可给。 */
    val focalAdvice: String? = null,
    /** 拍前功课清单（③ 先读再拍），恒非空。 */
    val preShootChecklist: List<String>,
    /** 每条建议的出处（三支柱话术，屏上/台账可读）。 */
    val reasons: List<String>,
)

object ArtisticGuidance {

    /** 宁欠勿曝：室内弱光存疑时的默认负偏。 */
    private const val DEFAULT_EV = -0.3f
    /** 反光/过曝重手压：保高光与暗部质感。 */
    private const val GLARE_PRESS_EV = -0.7f
    /** 真欠曝才提，且不越过多——守过曝界。 */
    private const val UNDER_LIFT_EV = 0.3f
    private const val UNDER_DEEP_RATIO = 0.55f
    private const val UNDER_DEEP_EV = 0.7f
    /** 高光占比超过此线：反光已成片状，建议长焦虚化。 */
    private const val SHEET_GLARE_RATIO = 0.25f

    fun advise(scene: ArtScene): ArtAdvice {
        val reasons = mutableListOf<String>()

        // ① 素描光影 → 曝光补偿（宁欠勿曝）
        val ev: Float = when {
            !scene.glarePass || scene.exposure == Exposure.OVER -> {
                reasons += "宁欠勿曝：高光${"%.0f".format(scene.highlightRatio * 100)}%压下去，保明暗交界线与暗部质感"
                GLARE_PRESS_EV
            }
            scene.exposure == Exposure.UNDER -> {
                if (scene.underRatio >= UNDER_DEEP_RATIO) {
                    reasons += "暗部${"%.0f".format(scene.underRatio * 100)}%大面积死黑——提亮但仍守过曝界"
                    UNDER_DEEP_EV
                } else {
                    reasons += "欠曝——小幅提亮暗部，宁欠勿曝守住高光"
                    UNDER_LIFT_EV
                }
            }
            else -> {
                reasons += "曝光过得去——按宁欠勿曝微负偏，光影层次留给暗部"
                DEFAULT_EV
            }
        }

        // ② 规避展柜反光 → 视角推荐 + 焦距建议
        var angleAdvice: String? = null
        var focalAdvice: String? = null
        if (!scene.glarePass || scene.highlightRatio >= SHEET_GLARE_RATIO) {
            angleAdvice = "反光了——非常规视角：左右移 15–30° 或侧两步，断开展柜玻璃的镜面反射方向"
            reasons += "避开展柜反光：镜面反射有方向，换个视角比拧参数管用"
            if (scene.highlightRatio >= SHEET_GLARE_RATIO) {
                focalAdvice = "长焦+大光圈虚化：把反光和环境一起挤出画，只留文物"
            }
        } else if (scene.edgeHugging) {
            angleAdvice = "贴边了——退半步，或换斜侧视角给画面留余量"
            reasons += "贴边目标出片紧：退半步留呼吸感"
        }
        if (scene.flashOn) {
            angleAdvice = (angleAdvice?.let { "$it；" } ?: "") + "关闪光——直闪只在玻璃上留一片白，文物照度也怕"
            reasons += "展柜里不用闪光：弱光正是质感，闪一按全毁"
        }

        // ③ 先读再拍 → 拍前研究（恒给的功课清单 + 类别定制）
        val checklist = mutableListOf(
            "先读再拍：查这件的功课（名称/年代/工艺），懂了才知道美在哪",
            "构图解构：找明暗交界线、定留白，想象成片再按快门",
        )
        val cat = scene.lockedCategory
        when {
            cat == "label" || cat == "book" || cat == "keyboard" ->
                checklist += "展签类：正对文字拍，对焦纸面纹理，避开玻璃斜射反光"
            // 未锁定不谈灵魂角度：连目标都没定，先读数完再说
            cat.isNotEmpty() ->
                checklist += "灵魂角度：平视/仰视/俯视/斜侧各扫一遍——一件展品值得 200 张的耐心"
        }

        return ArtAdvice(
            exposureCompensationEv = ev,
            angleAdvice = angleAdvice,
            focalAdvice = focalAdvice,
            preShootChecklist = checklist,
            reasons = reasons,
        )
    }

    /** 屏上一行式建议（提示带下方细字，agent 建议可见）。 */
    fun renderLine(advice: ArtAdvice): String {
        val parts = mutableListOf("三支柱：曝光 ${sign(advice.exposureCompensationEv)}EV")
        if (advice.angleAdvice != null) parts += "换视角/走位"
        advice.focalAdvice?.let { parts += "长焦虚化" }
        parts += "先读再拍"
        return parts.joinToString("｜")
    }

    private fun sign(ev: Float): String = if (ev >= 0) "+$ev" else "$ev"
}