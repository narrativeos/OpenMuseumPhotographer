package com.wangzan101.mika.photography

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * 摄影师版拍摄页（首片）：CameraX 预览+静帧管线、MediaPipe 检测锁定跟随、
 * 三指标 HUD、手动快门 + 智能体快门。
 *
 * 智能体逻辑（Mika 范式：说一句话，后台把活干了）：
 * - `adb shell am start -n <pkg>/.photography.PhotographyActivity` 开拍摄页；
 * - action [ACTION_SHOOT] 让 agent 直接驱动快门（onCreate/onNewIntent 都接）；
 * - 出片走系统相机计算摄影静帧管线，落相册 Pictures/Mika，回写台账。
 */
class PhotographyActivity : ComponentActivity() {

    companion object {
        /** agent 驱动快门：`am start -a com.wangzan101.mika.photography.action.SHOOT`。 */
        const val ACTION_SHOOT = "com.wangzan101.mika.photography.action.SHOOT"

        fun shootIntent(context: Context): Intent =
            Intent(ACTION_SHOOT).setPackage(context.packageName)
    }

    private lateinit var ledgerStore: LedgerStore
    private lateinit var photoLibrary: PhotoLibrary
    private lateinit var cameraExecutor: java.util.concurrent.ExecutorService
    private lateinit var detectorThread: java.util.concurrent.ExecutorService

    private var detector: TargetDetector? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null

    // -- 可组合状态（overlay/HUD 的数据源） ------------------------------------------------

    private val ui = PhotographyUiState()

    // -- 检测循环共享状态（分析线程写、快门读）----------------------------------------------

    @Volatile private var currentBox: Box? = null
    @Volatile private var postRotSize: Pair<Int, Int>? = null
    @Volatile private var candidates: List<Detection> = emptyList()
    @Volatile private var lockedCategory: String = ""
    @Volatile private var missTicks = 0
    @Volatile private var lastGray: IntArray? = null
    @Volatile private var graySize: Pair<Int, Int> = 0 to 0
    @Volatile private var stableTicks = 0
    @Volatile private var shooting = false
    @Volatile private var lastProcessMs = 0L
    @Volatile private var lastDetectLogMs = 0L
    @Volatile private var lastAdvice: ArtAdvice? = null
    @Volatile private var ledgerCache: Ledger? = null
    /** 闪光灯状态：首片无 torch 开关恒关（后片接 camera.js 的 torch 逻辑时翻）。 */
    @Volatile private var torchOn = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> if (!granted) ui.cameraError = "相机权限没给——拍摄页出不了画" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ledgerStore = LedgerStore(this)
        photoLibrary = PhotoLibrary(this)
        cameraExecutor = Executors.newSingleThreadExecutor()
        detectorThread = Executors.newSingleThreadExecutor()
        ledgerCache = ledgerStore.load()
        handleShootIntent(intent)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        setContent { PhotographyScreen(ui) { shoot() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShootIntent(intent)
    }

    /** agent 快门：intent 带 [ACTION_SHOOT] 就驱动一次拍摄（屏上计数跟着按）。 */
    private fun handleShootIntent(intent: Intent?) {
        if (intent?.action == ACTION_SHOOT) {
            ui.shutterTick++
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            // 等 Compose 把 PreviewView 挂上再绑相机（首帧 Composition 先于 onStart 完成，
            // 极端时序下轮询几次，不挡绑定）
            repeat(20) {
                if (ui.previewView != null) return@repeat
                delay(50)
            }
            bindCamera()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        detector?.close()
        cameraExecutor.shutdown()
        detectorThread.shutdown()
    }

    // -- 相机绑定（CameraX：Preview + ImageCapture + ImageAnalysis 三用） ---------------------

    private suspend fun cameraProvider(): ProcessCameraProvider =
        suspendCancellableCoroutine { cont ->
            val future = ProcessCameraProvider.getInstance(this)
            future.addListener(
                { if (cont.isActive) cont.resume(runCatching { future.get() }.getOrThrow()) },
                ContextCompat.getMainExecutor(this),
            )
        }

    private suspend fun bindCamera() {
        val provider = runCatching { cameraProvider() }.getOrElse {
            ui.cameraError = "相机服务起不来——${it.message}"; return
        }
        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(ui.previewView?.surfaceProvider)
        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(cameraExecutor) { proxy -> analyze(proxy) }
        runCatching {
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis,
            )
            imageCapture = capture
            ui.cameraReady = true
        }.onFailure { ui.cameraError = "相机打不开——${it.message}" }
        ensureDetector()
    }

    private fun ensureDetector() {
        if (detector != null) return
        val host = TargetDetector(applicationContext)
        detectorThread.execute {
            host.create().onSuccess {
                detector = host
                Log.i(TargetDetector.TAG, "检测器就绪，逐帧检测开跑")
            }.onFailure {
                Log.e(TargetDetector.TAG, "检测模型没跑起来", it)
                ui.detectorError = "检测模型没跑起来——引导退参考框（${it.message}）"
            }
        }
    }

    // -- 逐帧分析：检测（4Hz 节流）+ 锁定 EMA 跟随 + 三指标 + 平稳判定 ------------------------

    private fun analyze(proxy: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastProcessMs < 250) return // 4Hz 引导刷新，毫秒级计算
            lastProcessMs = now

            val rotation = proxy.imageInfo.rotationDegrees
            val rawW = proxy.width
            val rawH = proxy.height
            val postRot = if (rotation == 90 || rotation == 270) rawH to rawW else rawW to rawH
            postRotSize = postRot

            // 灰度原料：Y 平面下采样到 ~480 宽（指标计算标定）
            downsampleY(proxy, rawW)?.let { (gray, gw, gh) ->
                val prev = lastGray
                lastGray = gray
                graySize = gw to gh
                val motion = Metrics.motionScore(prev, gray)
                stableTicks = if (motion != null && motion < Metrics.MOTION_STILL) stableTicks + 1 else 0
            }

            // 检测：MediaPipe 原生 SDK（VIDEO 模式，帧时间戳单调）；
            // 一帧原料双用：YUV→RGB Bitmap 进检测，Y 平面已另走灰度指标
            val det = detector
            if (det != null && det.isReady) {
                val bitmap = YuvFrame.toBitmap(proxy)
                if (bitmap != null) {
                    val found = det.detectBitmap(bitmap, rotation)
                    val ranked = TargetRanking.rankTargets(found, postRot.first.toFloat(), postRot.second.toFloat())
                    if (System.currentTimeMillis() - lastDetectLogMs > 3000) {
                        lastDetectLogMs = System.currentTimeMillis()
                        Log.i(TargetDetector.TAG, "检测：帧内 ${found.size} 条 → 候选 ${ranked.size} 条"
                            + (ranked.firstOrNull()?.let { " 首候选 ${it.category}/${it.score}" } ?: ""))
                    }
                    if (ranked.isNotEmpty()) {
                        candidates = ranked
                        lockedCategory = ranked.first().category
                        val raw = ranked.first().box
                        currentBox = if (missTicks == 0) TargetRanking.smoothBox(currentBox, raw) else raw
                        missTicks = 0
                    } else {
                        missTicks++
                        if (missTicks > 2) { // 丢失 2 拍宽限
                            currentBox = null
                            candidates = emptyList()
                            lockedCategory = ""
                        }
                    }
                }
            }

            publishUiState()
        } finally {
            proxy.close()
        }
    }

    /** 发布 overlay/HUD 状态（Compose 侧读）。 */
    private fun publishUiState() {
        val box = currentBox
        val postRot = postRotSize ?: return
        val fw = postRot.first.toFloat()
        val fh = postRot.second.toFloat()
        val feedback = TargetRanking.boxFeedback(box, fw, fh)
        ui.overlayBox = if (feedback.locked) box else TargetRanking.fallbackBox(fw, fh)
        ui.overlayLocked = feedback.locked
        ui.overlayFrame = postRot

        // 提示带：未检出 → 引导理由；已锁定 → 稳住
        ui.guideTone = if (feedback.locked && feedback.level == GuideLevel.OK) {
            PhotographyUiState.GuideTone.LOCKED
        } else {
            PhotographyUiState.GuideTone.WARN
        }
        ui.guideText = when {
            !feedback.locked -> feedback.reasons.firstOrNull() ?: "未检出目标——把展签/展品置于画面中央"
            feedback.level == GuideLevel.OK ->
                if (candidates.size > 1) "已锁定——稳住手机（目标 ${candidates.size} 个候选）"
                else "已锁定——稳住手机"
            else -> feedback.reasons.joinToString(" ")
        }

        // 三指标（480 宽灰度、锁定框区域、artwork 阈值）
        val gray = lastGray
        val (gw, gh) = graySize
        if (gray != null && gw > 2 && gh > 2) {
            val eval = Metrics.evaluate(
                gray, gw, gh,
                box = box?.let { scaleBox(it, postRot, gw, gh) },
                thresholds = Metrics.thresholdsForRole("artwork"),
            )
            ui.sharpness = eval.sharpness
            ui.sharpnessPass = eval.sharpnessPass
            ui.exposure = eval.exposure
            ui.underRatio = eval.underRatio
            ui.highlightRatio = eval.highlightRatio
            ui.glarePass = eval.glarePass
            ui.evalPass = eval.pass
        }
        ui.stable = stableTicks >= 3
        // 三支柱建议（285）：锁定期才有艺术可谈——曝光补偿/视角/拍前功课
        val advice = if (feedback.locked) {
            currentAdvice(feedback)
        } else {
            ui.adviceLine = ""
            null
        }
        if (advice != null) {
            ui.adviceLine = ArtisticGuidance.renderLine(advice)
        }
        lastAdvice = advice
        val ledger = ledgerCache ?: return
        ui.panoLine = panoLine(ledger)
        ui.nextItemLine = LedgerLogic.nextDirection(ledger)
    }

    /** 建议曝光补偿下发：返回是否真动了补偿（动了才需要拍完复位）。 */
    private fun applyAdviceExposure(): Boolean {
        val cam = camera ?: return false
        val advice = lastAdvice ?: return false
        if (advice.exposureCompensationEv == 0f) return false
        return runCatching {
            // CameraX 曝光补偿一档 1/6 EV，档位区间随机型
            val range = cam.cameraInfo.exposureState.exposureCompensationRange
            val index = (advice.exposureCompensationEv * 6).roundToInt()
                .coerceIn(range.lower, range.upper)
            cam.cameraControl.setExposureCompensationIndex(index)
            true
        }.getOrDefault(false)
    }

    private fun resetExposure() {
        val cam = camera ?: return
        runCatching { cam.cameraControl.setExposureCompensationIndex(0) }
    }

    /** 三支柱建议的现场事实打包（publishUiState 与 shoot 同源）。 */
    private fun currentAdvice(feedback: GuideFeedback): ArtAdvice {        val edgeHug = feedback.reasons.any { it.contains("贴边") }
        return ArtisticGuidance.advise(
            ArtScene(
                exposure = ui.exposure,
                overRatio = ui.highlightRatio, // 高光占比即过曝面的代理指标（三指标同源）
                underRatio = ui.underRatio,
                glarePass = ui.glarePass,
                highlightRatio = ui.highlightRatio,
                edgeHugging = edgeHug,
                lockedCategory = lockedCategory,
                flashOn = torchOn,
            ),
        )
    }

    /** 间级链路的屏上呈现：全景缺席清单（有连拍帧兜底的厅不算缺）。 */
    private fun panoLine(ledger: Ledger): String {
        val gaps = PanoPlanner.panoGaps(ledger, photoLibrary.metas())
        if (gaps.rooms.isEmpty()) return ""
        if (gaps.missingPano.isEmpty()) return "间级：全景齐"
        val framed = gaps.framesOnly.toSet()
        val todo = gaps.missingPano.filter { it !in framed }
        return if (todo.isEmpty()) "间级：连拍帧已兜底" else "间级缺全景：${todo.joinToString("、")}"
    }

    /** 检测框（后旋转像素系）→ 灰度图坐标系。 */
    private fun scaleBox(box: Box, postRot: Pair<Int, Int>, gw: Int, gh: Int): Box {
        val sx = gw.toFloat() / postRot.first
        val sy = gh.toFloat() / postRot.second
        return Box(box.x * sx, box.y * sy, box.w * sx, box.h * sy)
    }

    /** 快门：手动按钮与 agent intent 同一入口（手动不受三指标门禁——求稳自己按）。 */
    fun shoot() {
        if (shooting) return
        val capture = imageCapture
        if (capture == null) {
            ui.flash("相机还没绑好——稍后再拍")
            return
        }
        shooting = true
        // 三支柱①：按建议下发曝光补偿（1/6 EV 一档，夹在设备档位区间内）
        val compensated = applyAdviceExposure()
        val temp = createTempFile("photography", ".jpg", cacheDir)
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(temp).build(),
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    shooting = false
                    if (compensated) resetExposure()
                    ui.flash("快门没响——${exc.message}")
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    lifecycleScope.launch {
                        val uri = withContext(Dispatchers.IO) {
                            photoLibrary.saveFromTempFile(this@PhotographyActivity, temp)
                        }
                        val ref = uri ?: temp.name
                        val item = withContext(Dispatchers.IO) {
                            val ledger = ledgerCache ?: ledgerStore.load()
                            val match = LedgerLogic.matchLedgerItem(ledger, categoryName = lockedCategory)
                            if (match.item != null) {
                                val role = LedgerLogic.recommendedRole(match.item) ?: "artwork"
                                val captured = LedgerLogic.markCaptured(ledger, match.item.id, ref, role, Instant.now().toString())
                                ledgerCache = ledger
                                ledgerStore.save(ledger)
                                captured
                            } else {
                                null // 散件：有照片即存，台账后补
                            }
                        }
                        photoLibrary.add(
                            PhotoLibrary.Record(ref, ref, PanoPlanner.PhotoMeta(), Instant.now().toString())
                        )
                        shooting = false
                        if (compensated) resetExposure()
                        ui.flash(
                            if (item != null) "已拍·已存——挂账 ${item.hall} ${item.name}"
                            else "已拍·已存"
                        )
                    }
                }
            },
        )
    }
}

/** 分析帧 → Y 平面下采样灰度（~480 宽）+ 尺寸。 */
private fun downsampleY(proxy: ImageProxy, rawW: Int): Triple<IntArray, Int, Int>? = runCatching {
    val plane = proxy.planes[0]
    val buf = plane.buffer
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val height = proxy.height
    if (rowStride <= 0 || height <= 0 || rawW <= 0) return null
    val factor = (rawW / 480).coerceAtLeast(1)
    val gw = rawW / factor
    val gh = height / factor
    if (gw < 3 || gh < 3) return null
    val out = IntArray(gw * gh)
    for (y in 0 until gh) {
        for (x in 0 until gw) {
            val idx = y * factor * rowStride + x * factor * pixelStride
            out[y * gw + x] = buf.get(idx).toInt() and 0xFF
        }
    }
    Triple(out, gw, gh)
}.getOrNull()