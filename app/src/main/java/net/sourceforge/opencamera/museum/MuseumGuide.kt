package net.sourceforge.opencamera.museum

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.time.Instant
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * 博物馆拍摄引导层（474 移植自 Mika fork 的 PhotographyActivity 检测循环）：
 * 吃 Open Camera 的 preview bitmap（[onPreviewFrame]，后台线程 4Hz 节流），
 * 出锁定框/三指标/提示带/角色标签状态给 [MuseumOverlay] 画；
 * 快门出片走 [onPhotoSaved] 挂台账 + 多角度备注。
 *
 * 线程模型：onPreviewFrame/onPhotoSaved 由相机侧后台线程调（与采撷君逐帧同源），
 * 发布状态全部 @Volatile 供绘制线程（onDraw）读——与 Preview.faces_detected 同款做法。
 */
class MuseumGuide(context: Context) {

    companion object {
        const val TAG = "Photography"

        // 提示带状态（与 Mika 版 GuideTone 一致）
        const val TONE_WARN = 0
        const val TONE_LOCKED = 1
        const val TONE_GLARE = 2
        const val TONE_FLASH = 3

        /** 引导刷新节流：250ms ≈ 4Hz（Mika 首片标定）。 */
        const val PROCESS_INTERVAL_MS = 250L
    }

    private val appContext = context.applicationContext

    private val ledgerStore = LedgerStore(appContext)
    private val photoLibrary = PhotoLibrary(appContext)

    @Volatile private var ledgerCache: Ledger? = null
    private val stateInit = Executors.newSingleThreadExecutor()

    // 检测器（宿主线程串行建/检/关）
    private var detector: TargetDetector? = null
    private var detectorFailed = false
    @Volatile var detectorError: String? = null
        private set

    // 检测循环共享状态
    @Volatile private var missTicks = 0
    @Volatile private var stableTicks = 0
    @Volatile private var prevGray: IntArray? = null
    @Volatile private var prevGraySize: Pair<Int, Int>? = null
    @Volatile private var lockedCategory: String = ""
    @Volatile private var currentBox: Box? = null
    @Volatile private var candidatesCount = 0
    @Volatile private var lastGlareHint = false
    private var lastProcessMs = 0L
    private var lastDetectLogMs = 0L

    // -- 发布状态（检测线程写、绘制线程读）----------------------------------------------

    @Volatile var enabled = true
        set(value) { field = value }

    @Volatile var overlayBox: Box? = null
    @Volatile var overlayLocked = false
    /** 锁定框坐标系（转正后帧宽高），overlay 用 cover 映射到画布。 */
    @Volatile var overlayFrame: Pair<Int, Int>? = null
    /** 锁定态入场动画起点（200ms 缩放淡入）；-1 = 未在锁定期。 */
    @Volatile var lockStartedMs = -1L
    /** 高光提示解除起点（琥珀 2s 淡回）。 */
    @Volatile var glareEndedMs = -1L

    @Volatile var guideTone = TONE_WARN
    @Volatile var guideText = "把展签/展品置于画面中央"
    @Volatile var modelBlindSpot = false  // 模型不识别场景主体（画作/雕塑）
    @Volatile var flashMsg: String? = null
    @Volatile var flashUntilMs = 0L

    // 三指标 HUD（顶部极细 bar）
    @Volatile var sharpnessPass = true
    @Volatile var exposureOk = true
    @Volatile var glarePass = true
    @Volatile var stable = false

    @Volatile var panoLine = ""
    @Volatile var nextItemLine = ""
    @Volatile var adviceLine = ""

    init {
        stateInit.execute { ledgerCache = ledgerStore.load() }
    }

    fun getDensity(): Float = appContext.resources.displayMetrics.density

    /** 检测循环入口：Open Camera 的 preview bitmap 刷新线程调（后台）。 */
    fun onPreviewFrame(bitmap: Bitmap, rotationDegrees: Int) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        if (now - lastProcessMs < PROCESS_INTERVAL_MS) return
        lastProcessMs = now

        val rawW = bitmap.width
        val rawH = bitmap.height
        if (rawW <= 2 || rawH <= 2) return
        val postRot = if (rotationDegrees == 90 || rotationDegrees == 270) rawH to rawW else rawW to rawH
        overlayFrame = postRot

        // 灰度原料：preview bitmap 即 ARGB_8888（~480 宽谱系，指标标定同源）
        val pixels = IntArray(rawW * rawH)
        runCatching { bitmap.getPixels(pixels, 0, rawW, 0, 0, rawW, rawH) }
        val gray = Metrics.grayFromRGBA(pixels, rawW, rawH)
        val prev = prevGray
        prevGray = gray
        prevGraySize = rawW to rawH
        val motion = Metrics.motionScore(prev, gray)
        stableTicks = if (motion != null && motion < Metrics.MOTION_STILL) stableTicks + 1 else 0

        // 检测：MediaPipe 原生 SDK（VIDEO 模式，帧时间戳单调）
        val det = ensureDetector()
        if (det != null) {
            // 检测器 native 侧的漏抛都关在门里：一帧坏了不影响预览刷新任务
            val found = runCatching { det.detectBitmap(bitmap, rotationDegrees) }
                .onFailure { Log.w(TAG, "检测器异常隔离：${it.message}") }
                .getOrDefault(emptyList())
            val ranked = TargetRanking.rankTargets(found, postRot.first.toFloat(), postRot.second.toFloat())
            if (now - lastDetectLogMs > 3000) {
                lastDetectLogMs = now
                Log.i(TAG, "检测：帧内 ${found.size} 条 → 候选 ${ranked.size} 条"
                    + (ranked.firstOrNull()?.let { " 首候选 ${it.category}/${it.score}" } ?: ""))
            }
            // 博物馆场景兆底：当所有检出目标都是小物件（< 10% 画面）而画作/展品不被
            // COCO 识别时，不要锁小书脊——用中央参考框引导。
            val frameArea2 = postRot.first.toFloat() * postRot.second.toFloat()
            val allSmall = ranked.isNotEmpty() && ranked.all { it.box.area < frameArea2 * 0.10f }
            if (ranked.isNotEmpty() && !allSmall) {
                modelBlindSpot = false
                candidatesCount = ranked.size
                lockedCategory = ranked[0].category
                val raw = ranked[0].box
                currentBox = if (missTicks == 0) TargetRanking.smoothBox(currentBox, raw) else raw
                missTicks = 0
            } else if (allSmall) {
                // 所有检出都是小物件——场景主体可能是模型盲区（画作/雕塑/青铜器）
                // 不锁小目标，显示「模型不认识这类目标」+ 中央参考框
                modelBlindSpot = true
                candidatesCount = 0
                lockedCategory = ""
                currentBox = null
                missTicks = 0
            } else {
                modelBlindSpot = false
                missTicks++
                if (missTicks > 2) { // 丢失 2 拍宽限
                    currentBox = null
                    candidatesCount = 0
                    lockedCategory = ""
                }
            }
        }

        publishState(now)
    }

    private fun ensureDetector(): TargetDetector? {
        if (detector != null || detectorFailed) return detector
        val d = TargetDetector(appContext)
        d.create().onFailure { Log.e(TAG, "检测模型没跑起来", it) }
        detector = if (d.isReady) {
            Log.i(TAG, "检测器就绪，逐帧检测开跑")
            d
        } else {
            detectorFailed = true
            detectorError = "检测模型没跑起来——引导退参考框"
            null
        }
        return detector
    }

    /** 发布 overlay/提示带状态（onPreviewFrame 尾部）。 */
    private fun publishState(now: Long) {
        val postRot = overlayFrame ?: return
        val fw = postRot.first.toFloat()
        val fh = postRot.second.toFloat()
        val feedback = TargetRanking.boxFeedback(currentBox, fw, fh)
        val wasLocked = overlayLocked
        overlayLocked = feedback.locked
        overlayBox = if (feedback.locked) currentBox else TargetRanking.fallbackBox(fw, fh)
        if (feedback.locked && !wasLocked) lockStartedMs = now
        if (!feedback.locked && wasLocked) { lockStartedMs = -1L; glareEndedMs = now }

        // 三指标：preview bitmap 像素直接算（box 区域按灰度图坐标裁剪）
        val bw = prevGraySize?.first ?: return
        val bh = prevGraySize?.second ?: 0
        var glarePassLocal = glarePass
        if (prevGray != null && bw > 2 && bh > 2) {
            val eval = Metrics.evaluate(
                prevGray!!, bw, bh,
                box = currentBox?.let { scaleBox(it, postRot, bw, bh) },
                thresholds = Metrics.thresholdsForRole("artwork"),
            )
            sharpnessPass = eval.sharpnessPass
            exposureOk = eval.exposure == Exposure.OK
            glarePassLocal = eval.glarePass
            glarePass = eval.glarePass
        }
        val glareHint = feedback.locked && !glarePassLocal
        if (lastGlareHint && !glareHint) glareEndedMs = now
        lastGlareHint = glareHint

        // 角色选择态可视化（474）：台账命中目标时取引导序下一角色标签
        val roleText = ledgerCache?.let { ledger ->
            val match = LedgerLogic.matchLedgerItem(ledger, categoryName = lockedCategory)
            match.item?.let { LedgerLogic.roleGuideText(LedgerLogic.recommendedRole(it)) } ?: ""
        } ?: ""

        // 提示带优先级：未检出 > 高光侧转补拍 > 角色标签/稳住 > 取景理由
        guideTone = when {
            !feedback.locked -> TONE_WARN
            glareHint -> TONE_GLARE
            else -> TONE_LOCKED
        }
        guideText = when {
            modelBlindSpot && !feedback.locked -> "场景主体可能是画作/雕塑（模型盲区）——置于中央参考框内"
            !feedback.locked -> feedback.reasons.firstOrNull() ?: "未检出目标——把展签/展品置于画面中央"
            glareHint -> "高光偏强——侧转 15°~30° 补拍一张"
            feedback.level == GuideLevel.OK -> when {
                roleText.isNotEmpty() -> roleText
                candidatesCount > 1 -> "已锁定——稳住手机（目标 $candidatesCount 个候选）"
                else -> "已锁定——稳住手机"
            }
            else -> feedback.reasons.joinToString(" ")
        }

        stable = stableTicks >= 3

        // 三支柱建议：锁定期才有艺术可谈
        if (feedback.locked) {
            val advice = ArtisticGuidance.advise(
                ArtScene(
                    exposure = if (exposureOk) Exposure.OK else Exposure.UNDER,
                    glarePass = glarePassLocal,
                    edgeHugging = feedback.reasons.any { it.contains("贴边") },
                    lockedCategory = lockedCategory,
                ),
            )
            adviceLine = ArtisticGuidance.renderLine(advice)
        } else {
            adviceLine = ""
        }

        val ledger = ledgerCache
        if (ledger != null) {
            panoLine = panoLine(ledger)
            nextItemLine = LedgerLogic.nextDirection(ledger)
        }
    }

    private fun panoLine(ledger: Ledger): String {
        val gaps = PanoPlanner.panoGaps(ledger, photoLibrary.metas())
        if (gaps.rooms.isEmpty()) return ""
        if (gaps.missingPano.isEmpty()) return "间级：全景齐"
        val framed = gaps.framesOnly.toSet()
        val todo = gaps.missingPano.filter { it !in framed }
        return if (todo.isEmpty()) "间级：连拍帧已兜底" else "间级缺全景：${todo.joinToString("、")}"
    }

    /** 检测框（转正后帧像素系）→ bitmap 灰度图坐标系。 */
    private fun scaleBox(box: Box, postRot: Pair<Int, Int>, gw: Int, gh: Int): Box {
        val sx = gw.toFloat() / postRot.first
        val sy = gh.toFloat() / postRot.second
        return Box(box.x * sx, box.y * sy, box.w * sx, box.h * sy)
    }

    // -- 快门挂账（474 闭环：台账 + 多角度 + 高光策略）------------------------------------

    /** 出片回调：Open Camera 存片线程调。ref = 相册 uri 或文件名。 */
    @Synchronized
    fun onPhotoSaved(ref: String) {
        runCatching {
            val ledger = ledgerCache ?: ledgerStore.load()
            var angleNote = ""
            var itemId: String? = null
            var posted = false
            val match = LedgerLogic.matchLedgerItem(ledger, categoryName = lockedCategory)
            if (match.item != null) {
                angleNote = MultiAngle.angleNote(match.item.photos.size, lastGlareHint)
                itemId = match.item.id
                val role = LedgerLogic.recommendedRole(match.item) ?: "artwork"
                val captured = LedgerLogic.markCaptured(
                    ledger, match.item.id, ref, role, Instant.now().toString(),
                )
                ledgerCache = ledger
                ledgerStore.save(ledger)
                flash("已拍·已存——挂账 ${captured.hall} ${captured.name}")
                posted = true
            } else {
                flash("已拍·已存")
            }
            photoLibrary.add(
                PhotoLibrary.Record(
                    ref, ref,
                    PanoPlanner.PhotoMeta(itemId = itemId),
                    Instant.now().toString(),
                    angleNote,
                )
            )
            if (posted) Log.i(TAG, "快门挂账：$ref")
        }.onFailure { Log.w(TAG, "快门挂账失败：${it.message}", it) }
    }

    /** 拍摄闭环提示：1.8 秒（采撷君 flashUntil 同款）。 */
    fun flash(msg: String) {
        flashMsg = msg
        flashUntilMs = System.currentTimeMillis() + 1800
    }

    fun close() {
        stateInit.shutdown()
        runCatching { detector?.close() }
        detector = null
    }
}