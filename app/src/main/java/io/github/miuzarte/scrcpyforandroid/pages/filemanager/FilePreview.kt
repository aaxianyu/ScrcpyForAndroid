package io.github.miuzarte.scrcpyforandroid.pages.filemanager

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import java.io.File

/** 一次待启动的预览：缓存件由 [FilePreview] 清理，意图交给界面用 action-result 启动。 */
internal data class PreviewLaunch(val file: File, val intent: Intent)

/**
 * 用系统「打开方式」预览被控设备上的文件。
 *
 * 外部应用读不到被控设备的文件系统，预览前必须先把文件拉到本机缓存；缓存件只服务这一次
 * 打开，回到应用即删，没人来收的残留按 [STALE_AGE_MILLIS] 过期清理。
 */
internal object FilePreview {

    /** 超过这个大小不预览：拉取、落盘与清理的成本超过「看一眼」的收益。 */
    const val MAX_BYTES = 50L * 1024 * 1024

    private const val PREVIEW_DIR = "filemanager-preview"

    /** 预览件的兜底寿命：交给外部应用后应用被系统杀掉时，靠它避免文件一直占着缓存。 */
    private const val STALE_AGE_MILLIS = 24L * 60 * 60 * 1000

    private val lock = Any()
    private var handedOffFile: File? = null
    private var stoppedSinceHandoff = false

    /** 未收录扩展名的类型：系统仍会列出能接任意内容的查看器。 */
    private const val FALLBACK_MIME = "application/octet-stream"

    /** 常见扩展名的 MIME；未收录的按二进制打开，不因扩展名拦下预览。 */
    private val MIME_TYPES = mapOf(
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "bmp" to "image/bmp",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "avif" to "image/avif",
        "ico" to "image/x-icon",
        "txt" to "text/plain",
        "log" to "text/plain",
        "ini" to "text/plain",
        "conf" to "text/plain",
        "properties" to "text/plain",
        "md" to "text/markdown",
        "markdown" to "text/markdown",
        "xml" to "text/xml",
        "json" to "application/json",
        "csv" to "text/csv",
        "html" to "text/html",
        "htm" to "text/html",
        "yaml" to "text/yaml",
        "yml" to "text/yaml",
        "pdf" to "application/pdf",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "mp3" to "audio/mpeg",
        "wav" to "audio/wav",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "opus" to "audio/opus",
        "mp4" to "video/mp4",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "3gp" to "video/3gpp",
        "mov" to "video/quicktime",
        "avi" to "video/x-msvideo",
    )

    fun mimeTypeFor(fileName: String): String =
        MIME_TYPES[fileName.substringAfterLast('.', "").lowercase()] ?: FALLBACK_MIME

    /** 落到缓存的暂存位置：同名旧件先清掉，免得外部应用打开上一次的残留。 */
    fun stagingFile(context: Context, fileName: String): File {
        val directory = File(context.cacheDir, PREVIEW_DIR).apply { mkdirs() }
        return File(directory, fileName).apply { if (exists()) delete() }
    }

    /**
     * 「打开方式」意图。结果码不能区分用户是选了应用还是关掉浮层，
     * 暂存件只能由应用退到后台再回到前台的生命周期清理。
     */
    fun buildIntent(context: Context, file: File, mimeType: String): Result<Intent> = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            // clipData 让「打开方式」里选中的应用一并拿到读权限
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        Intent.createChooser(view, null)
    }

    /** 登记即将交给外部应用的文件，等回到前台再删，避免还没读完就被清掉。 */
    fun markLaunched(file: File) {
        synchronized(lock) {
            handedOffFile = file
            stoppedSinceHandoff = false
        }
    }

    /** 应用退到后台：外部应用此刻可能还在读文件，不能删。 */
    fun onAppStopped() {
        synchronized(lock) { if (handedOffFile != null) stoppedSinceHandoff = true }
    }

    /** 回到前台即视为预览结束：外部应用已经离开前台，删掉本次预览件。 */
    fun onAppResumed() {
        val expired = synchronized(lock) {
            if (!stoppedSinceHandoff) return@synchronized null
            val file = handedOffFile ?: return@synchronized null
            handedOffFile = null
            stoppedSinceHandoff = false
            file
        }
        expired?.let(::deleteQuietly)
        pruneStale()
    }

    private fun pruneStale() {
        val directory = File(AppRuntime.context.cacheDir, PREVIEW_DIR)
        val cutoff = System.currentTimeMillis() - STALE_AGE_MILLIS
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) deleteQuietly(file)
        }
    }

    private fun deleteQuietly(file: File) {
        if (!file.delete() && file.exists()) Log.w("FilePreview", "cannot delete ${file.name}")
    }
}
