package com.wangzan101.mika.photography

import android.os.Handler
import android.os.Looper
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import kotlin.math.roundToInt

/**
 * 拍摄页 overlay 引导层的呈现状态（Compose 侧数据源）。
 * 相机/检测线程写，UI 读——全部 mutableStateOf，主线程发布。
 */
class PhotographyUiState {

    enum class GuideTone { WARN, LOCKED }

    var previewView by mutableStateOf<PreviewView?>(null)
    var cameraReady by mutableStateOf(false)
    var cameraError by mutableStateOf<String?>(null)
    var detectorError by mutableStateOf<String?>(null)

    /** agent 快门计数：intent 每驱动一次 +1，屏上 LaunchedEffect 跟着按快门。 */
    var shutterTick by mutableStateOf(0)

    // 锁定框（后旋转像素坐标系）+ 未锁定时的中央参考框
    var overlayBox by mutableStateOf<Box?>(null)
    var overlayLocked by mutableStateOf(false)
    var overlayFrame by mutableStateOf<Pair<Int, Int>?>(null)

    var guideTone by mutableStateOf(GuideTone.WARN)
    var guideText by mutableStateOf("把展签/展品置于画面中央")
    var flashMsg by mutableStateOf<String?>(null)

    // 三指标 HUD
    var sharpness by mutableStateOf(0f)
    var sharpnessPass by mutableStateOf(true)
    var exposure by mutableStateOf(Exposure.OK)
    var underRatio by mutableStateOf(0f)
    var highlightRatio by mutableStateOf(0f)
    var glarePass by mutableStateOf(true)
    var evalPass by mutableStateOf(true)
    var stable by mutableStateOf(false)

    var panoLine by mutableStateOf("")
    var nextItemLine by mutableStateOf("")

    /** 三支柱建议（桂昊雯：光影/避反光/先读再拍）——锁定期屏上可见。 */
    var adviceLine by mutableStateOf("")

    private val handler = Handler(Looper.getMainLooper())
    private var flashJob: Runnable? = null

    /** 拍摄闭环提示：「已拍·已存」闪 1.8 秒（采撷君 flashUntil 同款）。 */
    fun flash(msg: String) {
        flashJob?.let { handler.removeCallbacks(it) }
        flashMsg = msg
        val job = Runnable { flashMsg = null }
        flashJob = job
        handler.postDelayed(job, 1800)
    }
}

/** 拍摄页：预览铺满 + 引导 overlay + 底部 HUD（指标芯片、提示带、快门）。 */
@Composable
fun PhotographyScreen(ui: PhotographyUiState, onShutter: () -> Unit) {
    val context = LocalContext.current
    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    DisposableEffect(Unit) {
        ui.previewView = previewView
        onDispose { ui.previewView = null }
    }
    // agent 驱动快门：intent 计数变化就按一次
    LaunchedEffect(ui.shutterTick) {
        if (ui.shutterTick > 0) onShutter()
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )
        }
        // 引导 overlay：锁定框跟随 / 未锁定中央参考框
        if (ui.cameraError != null) {
            Text(
                ui.cameraError!!,
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
        }
        // 检测没跑起来也得看得见（首片真机冒烟就栽在这——静默退参考框）
        if (ui.detectorError != null) {
            Text(
                ui.detectorError!!,
                color = Color(0xFFFFB74D), fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp, start = 16.dp, end = 16.dp),
            )
        }
        LockOverlay(ui, Modifier.fillMaxSize())

        // 底部 HUD 悬浮叠在画面上：指标带 → 提示带（拍摄键正上方）→ 快门 → 指路
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MetricsRow(ui)
            Spacer(Modifier.height(8.dp))
            GuideBand(ui)
            // 三支柱建议：锁定期才显示（没目标谈不上艺术），琥珀色细字不抢提示带
            if (ui.adviceLine.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    ui.adviceLine,
                    color = Color(0xFFFFCC80), fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onShutter,
                modifier = Modifier.size(96.dp), // 底部中央拇指位的大快门
                shape = CircleShape,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White),
            ) {
                Box(Modifier.size(72.dp).clip(CircleShape).background(Color(0xFFE53935)))
            }
            if (ui.panoLine.isNotEmpty() || ui.nextItemLine.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    listOfNotNull(ui.panoLine.takeIf { it.isNotEmpty() }, ui.nextItemLine.takeIf { it.isNotEmpty() })
                        .joinToString("\n"),
                    color = Color(0xCCFFFFFF), fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** 指标 HUD 三芯片：清晰度 / 曝光 / 高光（定宽防抖布局，采撷君同款）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetricsRow(ui: PhotographyUiState) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MetricChip("清晰度 ${"%.1f".format(ui.sharpness)}", ui.sharpnessPass)
        val expText = when (ui.exposure) {
            Exposure.OK -> "曝光 正常"
            Exposure.OVER -> "曝光 过曝"
            Exposure.UNDER -> "曝光 欠曝"
        }
        MetricChip(expText, ui.exposure == Exposure.OK)
        MetricChip("高光 ${"%03d".format((ui.highlightRatio * 100).roundToInt())}%", ui.glarePass)
        if (ui.stable) MetricChip("端稳", true)
    }
}

@Composable
private fun MetricChip(text: String, pass: Boolean) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (pass) Color(0xB32E7D32) else Color(0xB3C62828))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, color = Color.White, fontSize = 12.sp)
    }
}

/** 提示带（拍摄键正上方）：未检出 / 已锁定稳住 / 已拍已存 的状态文案。 */
@Composable
private fun GuideBand(ui: PhotographyUiState) {
    val flash = ui.flashMsg
    val text = flash ?: ui.guideText
    val locked = flash != null || ui.guideTone == PhotographyUiState.GuideTone.LOCKED
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (locked) Color(0xB333691E) else Color(0xB337474F))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text,
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = if (locked) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

/**
 * 锁定框 overlay（drawOverlay 的 Compose 版）：
 * 锁定=绿框+角标显式呈现；未锁定=中央 60% 虚线参考位，不随机悬空。
 * cover 映射：等比放大铺满，居中裁切（与采撷君 object-fit:cover 同款）。
 */
@Composable
private fun LockOverlay(ui: PhotographyUiState, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val frame = ui.overlayFrame ?: return@Canvas
        val box = ui.overlayBox ?: return@Canvas
        val viewW = size.width
        val viewH = size.height
        val fw = frame.first.toFloat()
        val fh = frame.second.toFloat()
        if (fw <= 0 || fh <= 0 || viewW <= 0 || viewH <= 0) return@Canvas
        val scale = maxOf(viewW / fw, viewH / fh)
        val ox = (viewW - fw * scale) / 2f
        val oy = (viewH - fh * scale) / 2f
        fun X(v: Float) = v * scale + ox
        fun Y(v: Float) = v * scale + oy
        fun S(v: Float) = v * scale
        val x = X(box.x); val y = Y(box.y); val w = S(box.w); val h = S(box.h)
        if (ui.overlayLocked) {
            drawRect(
                color = Color(0xFF7FB069),
                topLeft = Offset(x, y), size = Size(w, h),
                style = Stroke(width = 3.dp.toPx()),
            )
            // 角标：锁定态显式呈现
            val t = maxOf(12f, minOf(30f, minOf(w, h) * 0.2f))
            val cw = 6.dp.toPx()
            for ((cx, cy, dx, dy) in listOf(
                Quadruple(x, y, 1f, 1f), Quadruple(x + w, y, -1f, 1f),
                Quadruple(x, y + h, 1f, -1f), Quadruple(x + w, y + h, -1f, -1f),
            )) {
                drawLine(Color(0xFFA8E08C), Offset(cx + dx * t, cy), Offset(cx, cy), cw)
                drawLine(Color(0xFFA8E08C), Offset(cx, cy), Offset(cx, cy + dy * t), cw)
            }
        } else {
            // 未锁定：退回中央固定参考位（虚线）
            val rw = viewW * 0.6f
            val rh = viewH * 0.6f
            drawRect(
                color = Color(0x8CFFFFFF),
                topLeft = Offset((viewW - rw) / 2, (viewH - rh) / 2),
                size = Size(rw, rh),
                style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(28f, 20f))),
            )
        }
    }
}

private data class Quadruple(val x: Float, val y: Float, val dx: Float, val dy: Float)