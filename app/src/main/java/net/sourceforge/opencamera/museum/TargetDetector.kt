package net.sourceforge.opencamera.museum

import android.content.Context
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.components.containers.Detection as MpDetection
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult
import java.nio.ByteBuffer

/**
 * 目标检测宿主：MediaPipe Tasks Vision 原生 Android SDK（不是 Web/WASM）。
 * 模型仓内自带（assets/models/efficientdet_lite0.tflite，7.3MB），不拉网络。
 * 逐帧 detect 出 [Detection] 列表；选框/两大类分流走 [TargetRanking] 纯逻辑。
 * 线程：create/detect/close 都在调用线程上串行（宿主保证：绑定线程 + 检测线程）。
 */
class TargetDetector(private val context: Context) {

    private var detector: ObjectDetector? = null
    private var lastTimestampMs = -1L
    /** GPU delegate 开关：逐帧检测跑不动（模拟器 swiftshader 常见）时退 CPU 重建。 */
    private var gpuMode = true

    val isReady: Boolean get() = detector != null

    /** 建检测器：模型 buffer 直接读 assets（GPU delegate，失败退 CPU）。
     *  MediaPipe 要求 direct/MappedByteBuffer——wrap 的 heap buffer 会报
     *  IllegalArgumentException（首片真机冒烟的根因）。 */
    @Synchronized
    fun create(): Result<Unit> = runCatching {
        val bytes = context.assets.open(ASSET_MODEL).use { it.readBytes() }
        fun directBuffer(): ByteBuffer =
            ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); rewind() }
        detector = runCatching {
            build(directBuffer(), gpu = gpuMode).also {
                Log.i(TAG, if (gpuMode) "检测器已建：GPU delegate" else "检测器已建：CPU delegate")
            }
        }.getOrElse {
            if (gpuMode) {
                Log.w(TAG, "GPU 建检测失败，退 CPU：${it.message}")
                gpuMode = false
            }
            build(directBuffer(), gpu = false).also { Log.i(TAG, "检测器已建：CPU delegate") }
        }
    }.onFailure { Log.e(TAG, "检测器创建失败", it) }

    private fun build(modelBuffer: ByteBuffer, gpu: Boolean): ObjectDetector {
        var base = BaseOptions.builder().setModelAssetBuffer(modelBuffer)
        if (gpu) base = base.setDelegate(Delegate.GPU)
        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(base.build())
            .setRunningMode(RunningMode.VIDEO)
            .setScoreThreshold(TargetRanking.MIN_SCORE)
            .setMaxResults(MAX_RESULTS)
            .setDisplayNamesLocale("en")
            .build()
        return ObjectDetector.createFromOptions(context, options)
    }

    /**
     * 逐帧检测（VIDEO 模式要求时间戳单调递增）。[rotationDegrees] 是分析帧的
     * 旋转角（相机 sensor → 屏），MediaPipe 内部转正后出框，出的坐标在转正后的
     * 像素系里。失败返回空列表不抛。
     */
    @Synchronized
    fun detect(mpImage: MPImage, rotationDegrees: Int): List<Detection> {
        val det = detector ?: return emptyList()
        var ts = System.currentTimeMillis()
        if (ts <= lastTimestampMs) ts = lastTimestampMs + 1
        lastTimestampMs = ts
        val opts = ImageProcessingOptions.builder().setRotationDegrees(rotationDegrees).build()
        val first = runCatching {
            val result: ObjectDetectorResult = det.detectForVideo(mpImage, opts, ts)
            result.detections().mapNotNull { d -> toBox(d) }
        }
        if (first.isFailure && gpuMode) {
            // 真机 GPU 一般能跑；模拟器 swiftshader 会 GL_INVALID_ENUM——退 CPU 重建重试一次。
            // 失败态图的 native close 也可能抛 MediaPipeException，全程包着。
            Log.w(TAG, "GPU 逐帧检测跑不动（${first.exceptionOrNull()?.message}）——退 CPU 重建")
            gpuMode = false
            runCatching { close() }
            runCatching { create() }
            val det2 = detector ?: return first.getOrDefault(emptyList())
            ts = System.currentTimeMillis()
            return runCatching {
                val result2: ObjectDetectorResult = det2.detectForVideo(mpImage, opts, ts)
                result2.detections().mapNotNull { d -> toBox(d) }
            }.onFailure { Log.w(TAG, "CPU 逐帧检测失败：${it.message}") }
                .getOrDefault(emptyList())
        }
        return first.onFailure { Log.w(TAG, "逐帧检测失败：${it.message}") }
            .getOrDefault(emptyList())
    }

    /** Bitmap 入口（静态帧/分析帧用，[rotationDegrees] 同 [detect]）。 */
    fun detectBitmap(bitmap: android.graphics.Bitmap, rotationDegrees: Int = 0): List<Detection> =
        detect(BitmapImageBuilder(bitmap).build(), rotationDegrees)

    private fun toBox(detection: MpDetection): Detection? {
        val bb = detection.boundingBox() ?: return null
        if (bb.width() <= 0f || bb.height() <= 0f) return null
        val cat = detection.categories().firstOrNull() ?: return null
        return Detection(
            category = categoryLabel(cat),
            score = cat.score(),
            box = Box(bb.left, bb.top, bb.width(), bb.height()),
        )
    }

    /**
     * 类别名：SDK 显示名优先；没给就按 COCO 编号兜底——启发式判定
     * （[TargetRanking.isFlatDetection]）依赖 person/cat/dog/book/keyboard 这些词。
     */
    private fun categoryLabel(cat: com.google.mediapipe.tasks.components.containers.Category): String {
        val named = cat.categoryName()
        if (!named.isNullOrEmpty()) return named.lowercase()
        return COCO_FALLBACK[cat.index()] ?: "object_${cat.index()}"
    }

    @Synchronized
    fun close() {
        detector?.close()
        detector = null
        lastTimestampMs = -1L
    }

    companion object {
        const val TAG = "Photography"
        const val ASSET_MODEL = "models/efficientdet_lite0.tflite"
        private const val MAX_RESULTS = 6

        /** 启发式判定要用的 COCO 类别兜底表（efficientdet_lite0 是 COCO 80 类模型）。 */
        private val COCO_FALLBACK = mapOf(
            0 to "person", 14 to "bird", 17 to "cat", 18 to "dog",
            66 to "keyboard", 67 to "cell phone", 73 to "book",
            56 to "wine glass", 46 to "mouse", 63 to "laptop", 74 to "clock",
            45 to "bottle", 47 to "tv", 58 to "vase", 64 to "remote",
        )
    }
}