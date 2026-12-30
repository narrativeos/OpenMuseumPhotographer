package net.sourceforge.opencamera.museum

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 实时三指标纯计算（采撷君 js/metrics.js 的 Kotlin 移植，可 JVM 单测）。
 * 清晰度：拉普拉斯方差；曝光：过曝/欠曝像素占比；反光：高光占比。
 * 不用 OCR，毫秒级；不合格当场给理由提示重拍。
 */

enum class Exposure { OK, OVER, UNDER }

/** 评估阈值（按 480 宽下采样灰度图标定）。 */
data class Thresholds(
    val sharpMin: Float = 60f,
    val overExposureRatio: Float = 0.35f,
    val underExposureRatio: Float = 0.40f,
    val overThresh: Int = 245,
    val underThresh: Int = 18,
    val highlightThresh: Int = 250,
    val highlightRatioMax: Float = 0.18f,
)

/** 三指标评估结果。[reasons] 是大字号重拍提示的原料（中文，现场可读）。 */
data class Evaluation(
    val sharpness: Float,
    val sharpnessPass: Boolean,
    val exposure: Exposure,
    val overRatio: Float,
    val underRatio: Float,
    val highlightRatio: Float,
    val glarePass: Boolean,
    val pass: Boolean,
    val reasons: List<String>,
)

object Metrics {

    val DEFAULT_THRESHOLDS = Thresholds()

    // 角色分治：label 小字最娇气→清晰度+反光严判；overview 大图最易过曝→曝光严判；
    // artwork 常规。
    fun thresholdsForRole(role: String?): Thresholds = when (role) {
        "label" -> Thresholds(sharpMin = 90f, highlightRatioMax = 0.10f, overExposureRatio = 0.30f)
        "overview" -> Thresholds(overExposureRatio = 0.22f, underExposureRatio = 0.35f)
        else -> DEFAULT_THRESHOLDS
    }

    /** 像素 ARGB（android.graphics 的 IntArray 形状）→ 灰度（0..255）。纯函数。 */
    fun grayFromRGBA(pixels: IntArray, width: Int, height: Int): IntArray {
        val gray = IntArray(width * height)
        for (i in 0 until width * height) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            gray[i] = ((r * 299 + g * 587 + b * 114) / 1000).coerceIn(0, 255)
        }
        return gray
    }

    /** 灰度平面（与 RGBA 转灰度等价的裸灰度输入）。 */
    fun grayFromRGBAChannel(rgba: ByteArray, width: Int, height: Int): IntArray {
        val gray = IntArray(width * height)
        for (i in 0 until width * height) {
            val r = rgba[i * 4].toInt() and 0xFF
            val g = rgba[i * 4 + 1].toInt() and 0xFF
            val b = rgba[i * 4 + 2].toInt() and 0xFF
            gray[i] = ((r * 299 + g * 587 + b * 114) / 1000).coerceIn(0, 255)
        }
        return gray
    }

    /** 灰度图裁剪后的区域。 */
    class GrayRegion(val gray: IntArray, val width: Int, val height: Int)

    /** 从灰度图裁一块区域（越界坐标夹到图内）。 */
    fun cropGray(gray: IntArray, width: Int, height: Int, box: Box): GrayRegion {
        val x0 = maxOf(0, minOf(width - 1, box.x.toInt()))
        val y0 = maxOf(0, minOf(height - 1, box.y.toInt()))
        val x1 = maxOf(x0 + 1, minOf(width, (box.x + box.w).toInt()))
        val y1 = maxOf(y0 + 1, minOf(height, (box.y + box.h).toInt()))
        val w = x1 - x0
        val h = y1 - y0
        val out = IntArray(w * h)
        for (y in 0 until h) {
            System.arraycopy(gray, (y0 + y) * width + x0, out, y * w, w)
        }
        return GrayRegion(out, w, h)
    }

    /** 4-邻域拉普拉斯核 [0,1,0;1,-4,1;0,1,0] 响应方差。 */
    fun laplacianVariance(gray: IntArray, width: Int, height: Int): Float {
        if (width < 3 || height < 3) return 0f
        val n = (width - 2) * (height - 2)
        val responses = FloatArray(n)
        var k = 0
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val i = y * width + x
                val v = 4f * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - width] - gray[i + width]
                responses[k++] = v
            }
        }
        var mean = 0f
        for (v in responses) mean += v
        mean /= n
        var sum = 0f
        for (v in responses) { val d = v - mean; sum += d * d }
        return sum / n
    }

    data class ExposureStats(val overRatio: Float, val underRatio: Float)

    fun exposureStats(gray: IntArray, thresholds: Thresholds = DEFAULT_THRESHOLDS): ExposureStats {
        var over = 0
        var under = 0
        for (v in gray) {
            if (v >= thresholds.overThresh) over++
            else if (v <= thresholds.underThresh) under++
        }
        val n = gray.size.coerceAtLeast(1)
        return ExposureStats(over.toFloat() / n, under.toFloat() / n)
    }

    fun highlightRatio(gray: IntArray, thresholds: Thresholds = DEFAULT_THRESHOLDS): Float {
        var hi = 0
        for (v in gray) if (v >= thresholds.highlightThresh) hi++
        return hi.toFloat() / gray.size.coerceAtLeast(1)
    }

    /**
     * 平稳判定（帧间差分，取轻的做：不需权限不需传感器）：
     * 480 宽灰度图逐帧平均绝对差，每 stride 像素采样防卡。纯函数。
     * 返回 null = 无前一帧/尺寸不合，不参与判定。
     */
    fun motionScore(prev: IntArray?, cur: IntArray?, stride: Int = 4): Float? {
        if (prev == null || cur == null || prev.size != cur.size || prev.isEmpty()) return null
        var sum = 0.0
        var n = 0
        var i = 0
        while (i < prev.size) {
            sum += abs(prev[i] - cur[i]).toDouble()
            n++
            i += stride
        }
        return if (n > 0) (sum / n).toFloat() else null
    }

    /** 平稳阈值：帧间平均差分低于此值算端稳（480 宽灰度、每 4 像素采样标校）。 */
    const val MOTION_STILL = 2.5f

    private fun pct(r: Float): String = "${(r * 100).roundToInt()}%"

    /**
     * 三指标评估。[box] 可空（=整幅）。
     */
    fun evaluate(
        gray: IntArray,
        width: Int,
        height: Int,
        box: Box? = null,
        thresholds: Thresholds = DEFAULT_THRESHOLDS,
    ): Evaluation {
        val region = if (box != null) cropGray(gray, width, height, box) else GrayRegion(gray, width, height)
        val sharpness = laplacianVariance(region.gray, region.width, region.height)
        val sharpnessPass = sharpness >= thresholds.sharpMin
        val stats = exposureStats(region.gray, thresholds)
        val glare = highlightRatio(region.gray, thresholds)
        val glarePass = glare <= thresholds.highlightRatioMax
        val exposure = when {
            stats.overRatio > thresholds.overExposureRatio -> Exposure.OVER
            stats.underRatio > thresholds.underExposureRatio -> Exposure.UNDER
            else -> Exposure.OK
        }
        val reasons = mutableListOf<String>()
        if (!sharpnessPass) reasons += "画面偏糊（清晰度 ${sharpness.roundToInt()} < ${thresholds.sharpMin.roundToInt()}），擦镜头/再稳一点"
        if (exposure == Exposure.OVER) reasons += "过曝过多（高光 ${pct(stats.overRatio)}），避开灯光直射角度"
        if (exposure == Exposure.UNDER) reasons += "欠曝过多（暗部 ${pct(stats.underRatio)}），挡一下顶光再拍"
        if (!glarePass) reasons += "反光太重（高光 ${pct(glare)}），侧两步躲开玻璃反射"
        return Evaluation(
            sharpness = kotlin.math.round(sharpness * 10f) / 10f,
            sharpnessPass = sharpnessPass,
            exposure = exposure,
            overRatio = stats.overRatio,
            underRatio = stats.underRatio,
            highlightRatio = glare,
            glarePass = glarePass,
            pass = sharpnessPass && exposure == Exposure.OK && glarePass,
            reasons = reasons,
        )
    }
}