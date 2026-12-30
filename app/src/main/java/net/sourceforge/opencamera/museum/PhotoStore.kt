package net.sourceforge.opencamera.museum

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 台账持久化：filesDir/photography/ledger.json（kotlinx.serialization）。 */
class LedgerStore(context: Context) {

    private val dir = File(context.filesDir, "photography").apply { mkdirs() }
    private val file = File(dir, "ledger.json")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    @Synchronized
    fun load(): Ledger = runCatching {
        if (!file.exists()) Ledger() else json.decodeFromString<Ledger>(file.readText())
    }.getOrDefault(Ledger())

    @Synchronized
    fun save(ledger: Ledger) {
        file.writeText(json.encodeToString(Ledger.serializer(), ledger))
    }
}

/**
 * 照片库：即拍即存落 MediaStore Pictures/Mika（相册可见），
 * 同时在 filesDir/photography/photos.json 记一份 meta 清单——
 * [PanoPlanner.panoGaps] 的缺席检测吃这份清单（间级全景 kind=pano / 连拍帧 burst）。
 */
class PhotoLibrary(context: Context) {

    private val dir = File(context.filesDir, "photography").apply { mkdirs() }
    private val file = File(dir, "photos.json")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    @kotlinx.serialization.Serializable
    data class Record(
        val id: String,
        val uri: String,
        val meta: PanoPlanner.PhotoMeta,
        val ts: String,
        /** 多角度补拍备注（474）：首拍空；高光补拍/多角度补拍时标注区分。 */
        val angleNote: String = "",
    )

    @Synchronized
    fun list(): List<Record> = runCatching {
        if (!file.exists()) emptyList() else json.decodeFromString<List<Record>>(file.readText())
    }.getOrDefault(emptyList())

    /** JPEG 存相册 Pictures/Mika，返回相册 uri；相册不可用时退到 app 私有目录。 */
    @Synchronized
    fun saveJpeg(context: Context, jpeg: ByteArray): String? {
        val name = "mika_photo_${stamp.format(Date())}.jpg"
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Mika")
                }
            }
            val resolver = context.contentResolver
            val uri: Uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching null
            resolver.openOutputStream(uri)?.use { it.write(jpeg) }
            uri.toString()
        }.getOrElse {
            // 兜底：私有目录（无相册权限/无相册的应用场景）
            runCatching {
                val out = File(context.filesDir, "photography/$name")
                out.writeBytes(jpeg)
                Uri.fromFile(out).toString()
            }.getOrNull()
        }
    }

    /** 从 ImageCapture 落盘的临时文件入库。返回 uri 或 null。 */
    @Synchronized
    fun saveFromTempFile(context: Context, tempFile: File): String? = runCatching {
        val bytes = tempFile.readBytes()
        tempFile.delete()
        saveJpeg(context, bytes)
    }.getOrNull()

    /** 记一条 meta 清单（挂台账/间级全景/连拍帧都经这里）。 */
    @Synchronized
    fun add(record: Record) {
        val all = list().toMutableList()
        all += record
        file.writeText(json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(Record.serializer()), all))
    }

    @Synchronized
    fun metas(): List<PanoPlanner.PhotoMeta> = list().map { it.meta }
}