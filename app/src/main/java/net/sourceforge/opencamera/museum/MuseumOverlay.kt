package net.sourceforge.opencamera.museum

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * 博物馆引导 overlay（474 视觉语言的 Canvas 版）：
 * 锁定框=绿 2dp 细线 + 圆角短线角标（200ms 缩放淡入）；
 * 未锁定=灰色极细虚线参考框；顶部三条极细指标 bar（绿=通过 红=超标）；
 * 提示带一行细字无背景（透明度区分状态，高光琥珀 2s 淡回）。
 * 不抢画面视线：全部低存在感绘制，快门归 Open Camera 原有 UI。
 */
object MuseumOverlay {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private const val AMBER = 0xFFFFB74D.toInt()
    private const val GREEN_LOCK = 0xFF7FB069.toInt()
    private const val GREEN_CORNER = 0xFFA8E08C.toInt()
    private const val GREEN_PASS = 0xFF2E7D32.toInt()
    private const val RED_FAIL = 0xFFEF5350.toInt()

    private const val APPEAR_MS = 200L
    private const val GLARE_FADE_MS = 2000L

    /** 绘制入口：DrawPreview.onDrawPreview 尾部调（绘制线程）。 */
    @JvmStatic
    fun draw(canvas: Canvas, guide: MuseumGuide) {
        val viewW = canvas.width.toFloat()
        val viewH = canvas.height.toFloat()
        if (viewW <= 0 || viewH <= 0) return
        val density = guide.getDensity()
        val now = System.currentTimeMillis()

        drawMetricsBars(canvas, guide, density, viewW)
        drawGuideBand(canvas, guide, density, viewW, viewH, now)
        drawLockOverlay(canvas, guide, density, viewW, viewH, now)
        drawBottomLines(canvas, guide, density, viewW, viewH)
    }

    /** 顶部三条极细指标 bar：清晰度/曝光/高光，绿=通过 红=超标。 */
    private fun drawMetricsBars(canvas: Canvas, guide: MuseumGuide, density: Float, viewW: Float) {
        val h = 2.5f * density
        val marginX = 24f * density
        val top = 10f * density
        val gap = 8f * density
        val usable = viewW - marginX * 2 - gap * 2
        val barW = usable / 3f
        val passes = listOf(guide.sharpnessPass, guide.exposureOk, guide.glarePass)
        for (i in 0 until 3) {
            paint.style = Paint.Style.FILL
            paint.color = if (passes[i]) (GREEN_PASS and 0x00FFFFFF) or 0x40000000 // 低透明度绿：正常态几乎不可见
            else (RED_FAIL and 0x00FFFFFF) or 0xE6000000.toInt()
            val left = marginX + i * (barW + gap)
            rect.set(left, top, left + barW, top + h)
            canvas.drawRoundRect(rect, h, h, paint)
        }
    }

    /** 提示带：一行细字居中，无背景色；闪报（快门闭环）压过一切。 */
    private fun drawGuideBand(
        canvas: Canvas, guide: MuseumGuide, density: Float,
        viewW: Float, viewH: Float, now: Long,
    ) {
        val flashActive = guide.flashMsg != null && now < guide.flashUntilMs
        val text: String
        val color: Int
        when {
            flashActive -> {
                text = guide.flashMsg!!
                color = (0xFFFFFFFF.toInt() and 0x00FFFFFF) or 0xF2000000.toInt()
            }
            guide.guideTone == MuseumGuide.TONE_GLARE -> {
                text = guide.guideText
                color = (AMBER and 0x00FFFFFF) or 0xE6000000.toInt()
            }
            guide.guideTone == MuseumGuide.TONE_LOCKED -> {
                text = guide.guideText
                color = (0xFFFFFFFF.toInt() and 0x00FFFFFF) or 0xD9000000.toInt()
            }
            else -> {
                text = guide.guideText
                color = (0xFFFFFFFF.toInt() and 0x00FFFFFF) or 0x73000000
            }
        }
        // 琥珀 2s 淡回：高光条件解除后 GLARE→LOCKED 的 2s 内做颜色插值
        if (!flashActive && guide.guideTone != MuseumGuide.TONE_GLARE &&
            guide.glareEndedMs in 1..now && now - guide.glareEndedMs < GLARE_FADE_MS
        ) {
            val frac = (now - guide.glareEndedMs) / GLARE_FADE_MS.toFloat()
            val a = ((AMBER and 0xFF000000.toInt()) shr 24) + (((color and 0xFF000000.toInt()) shr 24) - ((AMBER and 0xFF000000.toInt()) shr 24)) * frac
            val r = ((AMBER shr 16) and 0xFF) + (((color shr 16) and 0xFF) - ((AMBER shr 16) and 0xFF)) * frac
            val g = ((AMBER shr 8) and 0xFF) + (((color shr 8) and 0xFF) - ((AMBER shr 8) and 0xFF)) * frac
            val b = (AMBER and 0xFF) + ((color and 0xFF) - (AMBER and 0xFF)) * frac
            paint.color = (a.toInt() shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
        } else {
            paint.color = color
        }
        // 加大字号 + 暗底衬带确保可读
        paint.textSize = 16f * density
        paint.textAlign = Paint.Align.CENTER
        val y = 10f * density + 2.5f * density + 12f * density + 11f * density
        // 带暗底衬
        val textW = paint.measureText(text)
        val bgPaint = Paint()
        bgPaint.color = 0x99000000.toInt()
        bgPaint.style = Paint.Style.FILL
        canvas.drawRoundRect(
            android.graphics.RectF(
                viewW / 2f - textW / 2f - 12f * density,
                y - 14f * density,
                viewW / 2f + textW / 2f + 12f * density,
                y + 6f * density
            ),
            6f * density, 6f * density, bgPaint
        )
        canvas.drawText(text, viewW / 2f, y, paint)
    }

    /** 锁定框跟随 / 未锁定中央参考框（cover 映射与 474 Compose 版同款）。 */
    private fun drawLockOverlay(
        canvas: Canvas, guide: MuseumGuide, density: Float,
        viewW: Float, viewH: Float, now: Long,
    ) {
        val frame = guide.overlayFrame ?: return
        val box = guide.overlayBox ?: return
        val fw = frame.first.toFloat()
        val fh = frame.second.toFloat()
        if (fw <= 0 || fh <= 0) return
        val scale = max(viewW / fw, viewH / fh)
        val ox = (viewW - fw * scale) / 2f
        val oy = (viewH - fh * scale) / 2f
        fun x(v: Float) = v * scale + ox
        fun y(v: Float) = v * scale + oy
        fun s(v: Float) = v * scale

        if (!guide.overlayLocked) {
            // 未锁定：灰色极细虚线参考框（中央 60%）
            val rw = viewW * 0.6f
            val rh = viewH * 0.6f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f * density
            paint.pathEffect = DashPathEffect(floatArrayOf(14f * density, 18f * density), 0f)
            paint.color = 0x59B0BEC5.toInt()
            rect.set((viewW - rw) / 2f, (viewH - rh) / 2f, (viewW - rw) / 2f + rw, (viewH - rh) / 2f + rh)
            canvas.drawRect(rect, paint)
            paint.pathEffect = null
            return
        }

        var x0 = x(box.x); var y0 = y(box.y)
        var w = s(box.w); var h = s(box.h)
        // 锁定入场 200ms 缩放淡入：绕框中心收 12% 展开
        val started = guide.lockStartedMs
        var alpha = 255
        if (started in 1..now && now - started < APPEAR_MS) {
            val frac = (now - started) / APPEAR_MS.toFloat()
            val sc = 1.12f - 0.12f * frac
            val cx = x0 + w / 2f; val cy = y0 + h / 2f
            w *= sc; h *= sc
            x0 = cx - w / 2f; y0 = cy - h / 2f
            alpha = (255 * frac).toInt()
        }

        // 绿 2dp 细线
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * density
        paint.color = (GREEN_LOCK and 0x00FFFFFF) or (alpha shl 24)
        rect.set(x0, y0, x0 + w, y0 + h)
        canvas.drawRect(rect, paint)

        // 精致角标：圆角短线，臂长取框短边的 14%
        val arm = min(w, h) * 0.14f
        paint.strokeWidth = 2.5f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = (GREEN_CORNER and 0x00FFFFFF) or (alpha shl 24)
        drawCornerPair(canvas, x0, y0, 1f, 1f, arm)
        drawCornerPair(canvas, x0 + w, y0, -1f, 1f, arm)
        drawCornerPair(canvas, x0, y0 + h, 1f, -1f, arm)
        drawCornerPair(canvas, x0 + w, y0 + h, -1f, -1f, arm)
        paint.strokeCap = Paint.Cap.BUTT
    }

    private fun drawCornerPair(canvas: Canvas, cx: Float, cy: Float, dx: Float, dy: Float, arm: Float) {
        canvas.drawLine(cx + dx * arm, cy, cx, cy, paint)
        canvas.drawLine(cx, cy, cx, cy + dy * arm, paint)
    }

    /** 底部：间级/下一件指路 + 三支柱建议——带暗底衬、字号加大、行间距拉开。 */
    private fun drawBottomLines(canvas: Canvas, guide: MuseumGuide, density: Float, viewW: Float, viewH: Float) {
        val advice = guide.adviceLine
        val lines = listOf(guide.panoLine, guide.nextItemLine).filter { it.isNotEmpty() }
        if (advice.isEmpty() && lines.isEmpty()) return

        // 暗色半透明衬底，确保文字在任何画面上可读
        val bottomPad = 12f * density
        val lineH = 20f * density
        val totalH = (if (advice.isNotEmpty()) 1 else 0) + lines.size
        val blockH = totalH * lineH + bottomPad * 2
        val blockTop = viewH - blockH - 48f * density // 48dp 留空给快门按钮
        val bgPaint = Paint()
        bgPaint.color = 0x99000000.toInt()
        bgPaint.style = Paint.Style.FILL
        val cornerR = 8f * density
        canvas.drawRoundRect(
            android.graphics.RectF(24f * density, blockTop, viewW - 24f * density, blockTop + blockH),
            cornerR, cornerR, bgPaint
        )

        paint.textAlign = Paint.Align.CENTER
        var y = blockTop + bottomPad + 14f * density
        if (advice.isNotEmpty()) {
            paint.textSize = 13f * density
            paint.color = 0xCCFFCC80.toInt() // 琥珀色，可读
            canvas.drawText(advice, viewW / 2f, y, paint)
            y += lineH
        }
        for (line in lines.asReversed()) {
            paint.textSize = 13f * density
            paint.color = 0xCCFFFFFF.toInt()
            canvas.drawText(line, viewW / 2f, y, paint)
            y += lineH
        }
    }
}