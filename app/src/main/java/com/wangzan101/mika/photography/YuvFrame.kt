package com.wangzan101.mika.photography

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy

/**
 * YUV_420_888 分析帧 → Bitmap（检测入 MediaPipe 的原料）。
 * CameraX 1.4 没有 toMediaImage 扩展、手动转换 1280x720 @4Hz 扛得住——
 * 采撷君同款谱系：一帧原料双用（灰度指标走 Y 平面、检测走这里的 RGB）。
 */
object YuvFrame {

    fun toBitmap(proxy: ImageProxy): Bitmap? = runCatching {
        val width = proxy.width
        val height = proxy.height
        if (width <= 0 || height <= 0) return null
        val yPlane = proxy.planes[0]
        val uPlane = proxy.planes[1]
        val vPlane = proxy.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRow = yPlane.rowStride
        val yPix = yPlane.pixelStride
        val uvRow = uPlane.rowStride
        val uvPix = uPlane.pixelStride
        val pixels = IntArray(width * height)
        // BT.601 整数化：系数 ×1024 后右移 10 位
        for (row in 0 until height) {
            val yRowOff = row * yRow
            // 垂直半采样：U/V 的行取 row/2
            val uvRowOff = (row / 2) * uvRow
            val pixOut = row * width
            for (col in 0 until width) {
                val y = yBuf.get(yRowOff + col * yPix).toInt() and 0xFF
                val uvIdx = uvRowOff + (col / 2) * uvPix
                // 括号不能省：`and 0xFF - 128` 会先算 0xFF-128（优先级坑）
                val u = (uBuf.get(uvIdx).toInt() and 0xFF) - 128
                val v = (vBuf.get(uvIdx).toInt() and 0xFF) - 128
                val r = (y + ((1436 * v) shr 10)).coerceIn(0, 255)
                val gRaw = y - ((352 * u + 731 * v) shr 10)
                val g = gRaw.coerceIn(0, 255)
                val b = (y + ((1814 * u) shr 10)).coerceIn(0, 255)
                pixels[pixOut + col] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            }
        }
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }.getOrNull()
}