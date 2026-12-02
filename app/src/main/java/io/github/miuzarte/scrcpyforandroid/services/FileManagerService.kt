package io.github.miuzarte.scrcpyforandroid.services

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.nativecore.AdbSocketStream
import io.github.miuzarte.scrcpyforandroid.nativecore.NativeAdbService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.text.DecimalFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 目标路径已被占用：调用方据此区分「已存在同名文件夹」和通用的创建失败。 */
internal class RemotePathExistsException(message: String) : IOException(message)

enum class RemoteFileKind {
    Directory,
    Image,
    Video,
    Audio,
    Archive,
    Apk,
    Text,
    Link,
    Other,
}

data class RemoteFileEntry(
    val inode: Long?,
    val permissions: String,
    val hardLinks: Int?,
    val owner: String?,
    val group: String?,
    val sizeBytes: Long?,
    val modifiedAt: LocalDateTime?,
    val name: String,
    val fullPath: String,
    val symlinkTarget: String? = null,
    val kind: RemoteFileKind,
    val isDirectory: Boolean,
)

data class RemoteFileStat(
    val path: String,
    val name: String,
    val typeLabel: String?,
    val sizeBytes: Long?,
    val blocks: Long?,
    val ioBlockBytes: Long?,
    val inode: Long?,
    val hardLinks: Int?,
    val octalMode: String?,
    val permissions: String?,
    val uid: Long?,
    val uidName: String?,
    val gid: Long?,
    val gidName: String?,
    val accessTime: String?,
    val modifyTime: String?,
    val changeTime: String?,
    val device: String?,
    val deviceType: String?,
    val symlinkTarget: String?,
    val rawOutput: String,
) {
    val title: String
        get() = name.ifBlank { path }
}

data class DirectoryDownloadSnapshot(
    val remoteRootPath: String,
    val totalBytes: Long?,
    val directories: List<String>,
    val files: List<String>,
)

/** 目录子项计数：每批合并的目录数，以及单批 shell 的超时。 */
private const val CHILD_COUNT_BATCH = 200
private const val CHILD_COUNT_TIMEOUT_MS = 10_000L

/** 单次移动/复制之外的文件操作超时；移动、复制本身不设上限，由调用方按项推进。 */
private const val FILE_OP_TIMEOUT_MS = 10_000L

/** 删除整棵目录可能远超单次查询的耗时，超时后设备端是否删完无法确定。 */
private const val DELETE_TIMEOUT_MS = 120_000L

/** 目录快照的 du/find 可能跑很久，但设备失联时不能让交互式 shell 永久占用。 */
private const val SNAPSHOT_COMMAND_TIMEOUT_MS = 120_000L

/** shell 尾部回传退出码的标记前缀。 */
private const val EXIT_CODE_MARKER = "__RC="

/** 中断导入/导出时流或回调抛出的消息；调用方按「已中断」上报，不当失败。 */
private const val IO_ABORT_MESSAGE = "transfer aborted"

/** 按总量 1% 节流：64 KB 一块的回调太密，进度条会每帧都变。 */
private class ProgressThrottle(
    private val totalBytes: Long,
    private val onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit,
) {
    private val step = (totalBytes / 100).coerceAtLeast(256L * 1024L)
    private var lastReported = -1L

    fun report(doneBytes: Long, label: String, force: Boolean = false) {
        if (force || lastReported < 0 || doneBytes - lastReported >= step) {
            lastReported = doneBytes
            onProgress(doneBytes, totalBytes, label)
        }
    }
}

object FileManagerService {
    private val listTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val displayTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")
    private val listLineRegex = Regex(
        """^\s*(\d+)\s+([\-bcdlps][rwxstST-]{9})\s+(\d+)\s+(\S+)\s+(\S+)\s+(\d+)\s+(\d{4}-\d{2}-\d{2})\s+(\d{2}:\d{2})\s+(.+)$""",
    )

    /**
     * 设备端探测主外部存储：依次尝试 `$EXTERNAL_STORAGE` 与常见挂载点，`cd` 成功后用 `pwd`
     * 输出当前目录；只使用 POSIX 的 `[ -n ]`、`cd`、`pwd`。
     */
    private const val PROBE_MAIN_STORAGE =
        "for p in \"\$EXTERNAL_STORAGE\" /storage/emulated/0 /sdcard /mnt/sdcard; do " +
            "[ -n \"\$p\" ] && cd \"\$p\" 2>/dev/null && { pwd; exit; }; done; echo /"

    private val sizeFormatter = DecimalFormat("0.00")

    suspend fun listDirectory(path: String): List<RemoteFileEntry> = withContext(Dispatchers.IO) {
        // adb 的 shell 服务会给命令分配 pty，toybox ls 在 tty 上把名字里的空格转义成反斜杠加空格，
        // 解析出的路径在设备上并不存在。"-N" 关闭 tty 转义；不支持该选项的环境退回不带 -N 的写法。
        val target = quoteShellArg(pathForListCommand(path))
        val command = "ls -ail -N $target 2>/dev/null || ls -ail $target"
        val output = NativeAdbService.shell(withExitMarker(command), FILE_OP_TIMEOUT_MS)
        // 不可读的目录与空目录在输出上都是「没有条目」，只能靠退出码区分：
        // 静默返回空列表会让无权限目录看起来是空目录。
        if (parseExitCode(output) != 0) {
            throw IOException(shellFailureReason(output, R.string.fm_exception_list_failed))
        }
        output.lineSequence()
            // 只去掉 adb 可能带来的回车：名字本身允许以空格结尾，整行 trim 会把它们截掉
            .map { it.removeSuffix("\r") }
            .filter { it.isNotEmpty() }
            .filterNot { it.startsWith("total ") }
            .mapNotNull { parseListEntry(path, it) }
            .filterNot { it.name == "." || it.name == ".." }
            .sortedWith(
                compareByDescending<RemoteFileEntry> { it.isDirectory }
                    .thenBy { it.name.lowercase() },
            )
            .toList()
    }

    /**
     * 设备的主外部存储目录；探测失败退回 `/`。
     */
    suspend fun resolveInitialDirectory(): String = withContext(Dispatchers.IO) {
        val resolved = runCatching {
            NativeAdbService.shell(PROBE_MAIN_STORAGE, timeoutMs = 5_000L)
        }.getOrNull()
            ?.lineSequence()
            ?.map(String::trim)
            ?.lastOrNull { it.isNotBlank() }
        if (resolved != null && resolved.startsWith("/")) resolved else "/"
    }

    suspend fun stat(path: String): RemoteFileStat = withContext(Dispatchers.IO) {
        val output = NativeAdbService.shell(
            withExitMarker("stat ${quoteShellArg(path)}"),
            FILE_OP_TIMEOUT_MS,
        )
        if (parseExitCode(output) != 0) {
            throw IOException(shellFailureReason(output, R.string.fm_exception_stat_failed))
        }
        parseStat(path, output)
    }

    /** 设备端的规范路径（解析符号链接）；查询失败时原样返回。 */
    suspend fun realPath(path: String): String = withContext(Dispatchers.IO) {
        val output = runCatching {
            NativeAdbService.shell("readlink -f -- ${quoteShellArg(path)}", FILE_OP_TIMEOUT_MS)
        }.getOrNull()
        output?.lineSequence()
            ?.map { it.trim() }
            ?.lastOrNull { it.startsWith("/") }
            ?: path
    }

    /**
     * 把选中的文件推到设备目录。先写到目录内的隐藏临时文件，成功后再换成目标名：
     * 中途取消或失败只删临时文件，同名目标无论文件还是目录都不会被碰到。
     * 目标已是目录时换用不重名的名字，避免把目录当成可替换的文件。
     */
    suspend fun uploadFile(
        context: Context,
        uri: Uri,
        remoteDirectory: String,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): String = withContext(Dispatchers.IO) {
        NativeAdbService.ensureConnectionResponsive()
        val fileName = queryDisplayName(context.contentResolver, uri)
            ?.takeIf { it.isNotBlank() && it != "." && it != ".." && '/' !in it }
            ?: throw IOException(AppRuntime.stringResource(R.string.fm_exception_cannot_read_filename))
        var targetName = fileName
        val directTarget = joinRemotePath(remoteDirectory, fileName)
        if (exists(directTarget)) {
            val isDirectory = runShellExitCode(
                "[ -d ${quoteShellArg(directTarget)} ]",
                FILE_OP_TIMEOUT_MS,
            ) == 0
            if (isDirectory) targetName = uniqueName(listNames(remoteDirectory), fileName)
        }
        val remotePath = joinRemotePath(remoteDirectory, targetName)
        val tempPath = joinRemotePath(
            remoteDirectory,
            ".sfa-upload-${System.nanoTime()}.part",
        )
        val totalBytes = queryDisplaySize(context.contentResolver, uri)
        val reporter = ProgressThrottle(totalBytes, onProgress)
        var doneBytes = 0L
        try {
            val source = requireNotNull(context.contentResolver.openInputStream(uri)) {
                AppRuntime.stringResource(R.string.fm_exception_cannot_read_selected_file)
            }
            source.use { input ->
                // push 按块读入参流：在 read 上拦取消，正在写的块结束前就能停下
                val guarded = object : FilterInputStream(input) {
                    private fun checkCancelled() {
                        if (isCancelled()) throw IOException(IO_ABORT_MESSAGE)
                    }

                    override fun read(): Int {
                        checkCancelled()
                        return super.read()
                    }

                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        checkCancelled()
                        return super.read(b, off, len)
                    }
                }
                NativeAdbService.push(guarded, tempPath) { chunk ->
                    doneBytes += chunk
                    reporter.report(doneBytes, fileName)
                }
            }
            if (isCancelled()) throw IOException(IO_ABORT_MESSAGE)
            runShellOrThrow("mv -f -- ${quoteShellArg(tempPath)} ${quoteShellArg(remotePath)}", FILE_OP_TIMEOUT_MS)
            reporter.report(doneBytes, fileName, force = true)
        } catch (error: Throwable) {
            // 外层协程已被取消时普通的挂起清理会被跳过，临时文件就会留在设备上
            withContext(NonCancellable) {
                runCatching { deleteEntry(tempPath) }
            }
            throw error
        }
        return@withContext remotePath
    }

    suspend fun createDirectory(
        parentDirectory: String,
        directoryName: String,
    ): String = withContext(Dispatchers.IO) {
        val trimmedName = directoryName.trim()
        if (trimmedName.contains('/')) {
            throw IOException(AppRuntime.stringResource(R.string.fm_snack_folder_name_invalid))
        }
        val sanitizedName = trimmedName.takeIf { it.isNotBlank() }
            ?: throw IOException(AppRuntime.stringResource(R.string.fm_exception_folder_name_empty))
        val remotePath = joinRemotePath(parentDirectory, sanitizedName)
        NativeAdbService.ensureConnectionResponsive()
        // mkdir 遇到同名目录直接失败；先判重才能把重名与其它错误分开提示
        if (exists(remotePath)) {
            throw RemotePathExistsException(AppRuntime.stringResource(R.string.fm_snack_folder_exists))
        }
        runShellOrThrow("mkdir ${quoteShellArg(remotePath)}", FILE_OP_TIMEOUT_MS)
        return@withContext remotePath
    }

    /**
     * 批量统计目录的直接子项数：一条 shell 拿回整页目录的计数，按传入顺序对应。
     *
     * 单个目录一次 shell 会让浮层翻页时排一列队；按 [CHILD_COUNT_BATCH] 个一批合并执行。
     * `ls -A` 计入隐藏项，`2>/dev/null` 让不可读目录计 0，`wc -l` 的输出顺序
     * 与 `for` 的变量顺序一致。超时或输出缺行时该目录不给计数，调用方只显示日期。
     */
    suspend fun countDirectoryChildren(paths: List<String>): Map<String, Long> =
        withContext(Dispatchers.IO) {
            if (paths.isEmpty()) return@withContext emptyMap()
            val counts = LinkedHashMap<String, Long>(paths.size)
            paths.chunked(CHILD_COUNT_BATCH).forEach { chunk ->
                val command = "for d in ${chunk.joinToString(" ") { quoteShellArg(it) }}; do " +
                    "n=\$(ls -A \"\$d\" 2>/dev/null | wc -l); echo \"\$n\"; done"
                val output = runCatching {
                    NativeAdbService.shell(command, timeoutMs = CHILD_COUNT_TIMEOUT_MS)
                }.getOrNull() ?: return@forEach
                val lines = output.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toList()
                chunk.forEachIndexed { index, path ->
                    lines.getOrNull(index)?.toLongOrNull()?.let { counts[path] = it }
                }
            }
            counts
        }

    /** 设备端路径是否存在，悬空符号链接也算存在。 */
    suspend fun exists(remotePath: String): Boolean = withContext(Dispatchers.IO) {
        val target = quoteShellArg(remotePath)
        runShellExitCode("[ -e $target ] || [ -L $target ]", FILE_OP_TIMEOUT_MS) == 0
    }

    /** 目录里的全部名字（含隐藏项），移动/复制前用它判断重名。 */
    suspend fun listNames(directoryPath: String): Set<String> = withContext(Dispatchers.IO) {
        // 名字按 ls 原样取回，否则含空格的名字在 pty 上会带转义反斜杠，与设备上的实际名字对不上
        val target = quoteShellArg(directoryPath)
        val output = NativeAdbService.shell(
            withExitMarker("ls -A1 -N $target 2>/dev/null || ls -A1 $target"),
            timeoutMs = FILE_OP_TIMEOUT_MS,
        )
        if (parseExitCode(output) != 0) {
            throw IOException(shellFailureReason(output, R.string.fm_exception_list_failed))
        }
        output.lineSequence()
            .map { it.removeSuffix("\r") }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    suspend fun moveEntry(sourcePath: String, targetPath: String) = withContext(Dispatchers.IO) {
        runShellOrThrow("mv -f -- ${quoteShellArg(sourcePath)} ${quoteShellArg(targetPath)}")
    }

    suspend fun copyEntry(sourcePath: String, targetPath: String) = withContext(Dispatchers.IO) {
        // cp -a 保留属性与符号链接；个别 toybox 版本缺 -a 时退回 -R -p
        val source = quoteShellArg(sourcePath)
        val target = quoteShellArg(targetPath)
        runShellOrThrow("cp -a -- $source $target 2>/dev/null || cp -R -p -- $source $target")
    }

    /**
     * 替换 [targetPath]：先把目标改名到 [backupPath]，再用 [operation] 写入新内容。
     *
     * 写入失败时在不可取消区恢复原目标；[moving] 为 true 且源条目已不存在时，
     * 目标已有内容说明 mv 可能已经完成，保留新目标与备份并抛错，不能删掉可能已经搬过来的数据；
     * 目标也为空则说明 mv 未落地，移回备份后抛原错误。
     * 成功后删除备份；删除失败时保留备份，不回滚已完成的替换。
     */
    suspend fun replaceEntry(
        sourcePath: String,
        targetPath: String,
        backupPath: String,
        moving: Boolean,
        operation: suspend () -> Unit,
    ) = withContext(Dispatchers.IO) {
        try {
            moveEntry(targetPath, backupPath)
        } catch (error: Throwable) {
            // 改名可能已经完成但响应丢失：目标空了、备份在，就把它移回去
            withContext(NonCancellable) {
                val moved = runCatching {
                    !exists(targetPath) && exists(backupPath)
                }.getOrDefault(false)
                if (moved) {
                    val restored = runCatching { moveEntry(backupPath, targetPath) }
                    if (restored.isFailure) {
                        throw IOException(
                            AppRuntime.stringResource(
                                R.string.fm_exception_replace_backup_kept,
                                backupPath,
                            ),
                            restored.exceptionOrNull() ?: error,
                        )
                    }
                }
            }
            throw error
        }
        try {
            operation()
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                val sourceStillThere = !moving ||
                    runCatching { exists(sourcePath) }.getOrDefault(false)
                if (!sourceStillThere) {
                    // 源与目标都不存在时 mv 未落地，备份可以安全移回
                    val targetStillThere = runCatching { exists(targetPath) }.getOrDefault(true)
                    if (!targetStillThere) {
                        val restored = runCatching { moveEntry(backupPath, targetPath) }
                        if (restored.isFailure) {
                            throw IOException(
                                AppRuntime.stringResource(
                                    R.string.fm_exception_replace_backup_kept,
                                    backupPath,
                                ),
                                restored.exceptionOrNull() ?: error,
                            )
                        }
                        throw error
                    }
                    throw IOException(
                        AppRuntime.stringResource(
                            R.string.fm_exception_replace_backup_kept,
                            backupPath,
                        ),
                        error,
                    )
                }
                val deleted = runCatching { deleteEntry(targetPath) }
                if (deleted.isFailure) {
                    throw IOException(
                        AppRuntime.stringResource(
                            R.string.fm_exception_replace_backup_kept,
                            backupPath,
                        ),
                        deleted.exceptionOrNull() ?: error,
                    )
                }
                // 目标没删干净时 mv 会把备份移进残留目录，宁可保留备份也不再动目标
                val targetStillThere = runCatching { exists(targetPath) }.getOrDefault(true)
                if (targetStillThere) {
                    throw IOException(
                        AppRuntime.stringResource(
                            R.string.fm_exception_replace_backup_kept,
                            backupPath,
                        ),
                        error,
                    )
                }
                val restored = runCatching { moveEntry(backupPath, targetPath) }
                if (restored.isFailure) {
                    throw IOException(
                        AppRuntime.stringResource(
                            R.string.fm_exception_replace_backup_kept,
                            backupPath,
                        ),
                        restored.exceptionOrNull() ?: error,
                    )
                }
            }
            throw error
        }
        try {
            deleteEntry(backupPath)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // 替换已完成；删除备份失败时保留备份，避免把新目标回滚掉
        }
    }

    suspend fun deleteEntry(remotePath: String) = withContext(Dispatchers.IO) {
        // 列表解析一旦把名字丢空，fullPath 会退化成父目录；rm -rf 对空名字的父目录会整棵删掉。
        // 这里只放行带确定名字的路径，父目录、根目录与 "."/".." 一律拒绝。
        val normalized = remotePath.trimEnd('/')
        val name = normalized.substringAfterLast('/')
        if (normalized.isEmpty() || normalized == "/" || name.isEmpty() ||
            name == "." || name == ".."
        ) {
            throw IOException("refusing to delete unsafe path: $remotePath")
        }
        runShellOrThrow("rm -rf -- ${quoteShellArg(normalized)}", DELETE_TIMEOUT_MS)
    }

    /**
     * 执行一条命令并取回退出码。命令放进子 shell 再重定向，调用方不必自己处理
     * 标准错误与尾部标记；失败时抛出的错误带上设备给出的原因。
     */
    private suspend fun runShellExitCode(command: String, timeoutMs: Long): Int =
        parseExitCode(NativeAdbService.shell(withExitMarker(command), timeoutMs))

    /**
     * 失败命令的说明：设备给出的原因优先，权限与路径缺失换成应用内的文案，
     * 设备什么都没说时用 [fallbackRes]。
     */
    private fun shellFailureReason(output: String, fallbackRes: Int): String {
        val reason = output.lineSequence()
            .map { it.trim() }
            .filterNot { it.startsWith(EXIT_CODE_MARKER) }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        return when {
            reason.contains("Permission denied", ignoreCase = true) ->
                AppRuntime.stringResource(R.string.fm_exception_permission_denied)

            reason.contains("No such file", ignoreCase = true) ->
                AppRuntime.stringResource(R.string.fm_exception_path_missing)

            reason.isNotEmpty() -> reason
            else -> AppRuntime.stringResource(fallbackRes)
        }
    }

    private suspend fun runShellOrThrow(command: String, timeoutMs: Long = 0L) {
        val output = NativeAdbService.shell(withExitMarker(command), timeoutMs)
        val exitCode = parseExitCode(output)
        if (exitCode != 0) {
            val reason = output.lineSequence()
                .filterNot { it.trim().startsWith(EXIT_CODE_MARKER) }
                .joinToString("\n")
                .trim()
            throw IOException(reason.ifBlank { "exit code $exitCode" })
        }
    }

    private fun withExitMarker(command: String): String =
        "( $command ) 2>&1; echo $EXIT_CODE_MARKER\$?"

    private fun parseExitCode(output: String): Int = output.lineSequence()
        .map(String::trim)
        .lastOrNull { it.startsWith(EXIT_CODE_MARKER) }
        ?.removePrefix(EXIT_CODE_MARKER)
        ?.toIntOrNull()
        ?: -1

    /** 单文件直写 Download/Scrcpy：成功返回落盘文件，失败或被中断返回 null。 */
    suspend fun downloadFileToPublicDownloads(
        remotePath: String,
        fileName: String,
        totalBytes: Long = 0L,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): File? = withContext(Dispatchers.IO) {
        var targetFile: File? = null
        val reporter = ProgressThrottle(totalBytes, onProgress)
        var doneBytes = 0L
        val succeeded = runCatching {
            NativeAdbService.ensureConnectionResponsive()
            val targetRoot = PublicDirs.transferDirectory()
            ensureDirectoryExists(targetRoot)
            val target = uniqueFile(targetRoot, fileName)
            targetFile = target
            target.outputStream().use { output ->
                NativeAdbService.pull(remotePath, output) { chunk ->
                    doneBytes += chunk
                    if (isCancelled()) throw ExportCancelledException()
                    reporter.report(doneBytes, fileName)
                }
            }
            reporter.report(doneBytes, fileName, force = true)
        }.isSuccess
        if (!succeeded) targetFile?.delete()
        targetFile.takeIf { succeeded }
    }

    suspend fun downloadDirectoryToPublicDownloads(
        snapshot: DirectoryDownloadSnapshot,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): Boolean = withContext(Dispatchers.IO) {
        var destinationRoot: File? = null
        val totalBytes = snapshot.totalBytes ?: 0L
        val reporter = ProgressThrottle(totalBytes, onProgress)
        var doneBytes = 0L
        val succeeded = runCatching {
            NativeAdbService.ensureConnectionResponsive()
            val rootName = snapshot.remoteRootPath.substringAfterLast('/').ifBlank { "Scrcpy" }
            val publicRoot = PublicDirs.transferDirectory()
            ensureDirectoryExists(publicRoot)
            destinationRoot = uniqueDirectory(publicRoot, rootName)
            // 空目录没有子项可遍历，根目录本身也要建出来
            ensureDirectoryExists(destinationRoot)
            snapshot.directories.sortedBy { it.length }.forEach { relativePath ->
                ensureDirectoryExists(File(destinationRoot, relativePath))
            }
            snapshot.files.forEach { relativePath ->
                if (isCancelled()) throw ExportCancelledException()
                val targetFile = File(destinationRoot, relativePath)
                ensureDirectoryExists(targetFile.parentFile)
                targetFile.outputStream().use { output ->
                    NativeAdbService.pull(
                        joinRemotePath(snapshot.remoteRootPath, relativePath),
                        output,
                    ) { chunk ->
                        doneBytes += chunk
                        if (isCancelled()) throw ExportCancelledException()
                        reporter.report(doneBytes, relativePath)
                    }
                }
            }
            reporter.report(doneBytes, "", force = true)
        }.isSuccess
        if (!succeeded) destinationRoot?.deleteRecursively()
        succeeded
    }

    /**
     * 导出到用户选的目录（低版本没有 Download 直写权限时走这里）。
     * 中断或失败会删掉刚创建的文档，目标目录里不留半个文件。
     */
    suspend fun downloadFileToTree(
        context: Context,
        treeUri: Uri,
        remotePath: String,
        fileName: String,
        totalBytes: Long = 0L,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): Uri? = withContext(Dispatchers.IO) {
        var target: Uri? = null
        val reporter = ProgressThrottle(totalBytes, onProgress)
        var doneBytes = 0L
        val succeeded = runCatching {
            NativeAdbService.ensureConnectionResponsive()
            val rootDocument = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
            val created = createUniqueDocument(
                context,
                rootDocument,
                fileName,
                guessMimeType(fileName),
            )
            target = created
            context.contentResolver.openOutputStream(created, "w").use { output ->
                requireNotNull(output) {
                    AppRuntime.stringResource(R.string.fm_exception_cannot_write_target)
                }
                NativeAdbService.pull(remotePath, output) { chunk ->
                    doneBytes += chunk
                    if (isCancelled()) throw ExportCancelledException()
                    reporter.report(doneBytes, fileName)
                }
            }
            reporter.report(doneBytes, fileName, force = true)
        }.isSuccess
        if (!succeeded) {
            runCatching {
                target?.let { DocumentsContract.deleteDocument(context.contentResolver, it) }
            }
        }
        target.takeIf { succeeded }
    }

    suspend fun downloadDirectoryToTree(
        context: Context,
        treeUri: Uri,
        snapshot: DirectoryDownloadSnapshot,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): Boolean = withContext(Dispatchers.IO) {
        var folderRoot: Uri? = null
        val createdFiles = mutableListOf<Uri>()
        val createdDirectories = mutableListOf<Uri>()
        val reporter = ProgressThrottle(snapshot.totalBytes ?: 0L, onProgress)
        var doneBytes = 0L
        val succeeded = runCatching {
            NativeAdbService.ensureConnectionResponsive()
            val rootDocument = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
            val folderName = snapshot.remoteRootPath.substringAfterLast('/').ifBlank { "Scrcpy" }
            val created = createUniqueDirectoryDocument(context, rootDocument, folderName)
            folderRoot = created

            snapshot.directories.sortedBy { it.length }.forEach { relativePath ->
                ensureTreeDirectory(context, created, relativePath, createdDirectories)
            }

            snapshot.files.forEach { relativePath ->
                if (isCancelled()) throw ExportCancelledException()
                val parentRelativePath = relativePath.substringBeforeLast('/', "")
                val fileName = relativePath.substringAfterLast('/')
                val parentDocument = ensureTreeDirectory(
                    context,
                    created,
                    parentRelativePath,
                    createdDirectories,
                )
                val target =
                    createUniqueDocument(context, parentDocument, fileName, guessMimeType(fileName))
                createdFiles += target
                context.contentResolver.openOutputStream(target, "w").use { output ->
                    requireNotNull(output) {
                        AppRuntime.stringResource(R.string.fm_exception_cannot_write_target)
                    }
                    NativeAdbService.pull(
                        joinRemotePath(snapshot.remoteRootPath, relativePath),
                        output,
                    ) { chunk ->
                        doneBytes += chunk
                        if (isCancelled()) throw ExportCancelledException()
                        reporter.report(doneBytes, relativePath)
                    }
                }
            }
            reporter.report(doneBytes, "", force = true)
        }.isSuccess
        if (!succeeded) {
            // 部分 DocumentsProvider 删除目录不会连带清空子项，已写入的文件逐个删掉；
            // 目录本身仍尝试删除，空目录留在目标里比半成品更难清理
            createdFiles.asReversed().forEach { document ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, document) }
            }
            createdDirectories.asReversed().forEach { document ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, document) }
            }
            runCatching {
                folderRoot?.let { DocumentsContract.deleteDocument(context.contentResolver, it) }
            }
        }
        succeeded
    }

    /**
     * 导出所选项为一个 zip：主控机本地流式打包，被控端只负责逐项拉取。
     *
     * 目录项先取快照再逐个文件拉取，zip 里保留目录结构；空目录也写入条目，解压后不丢。
     * 失败或取消时删除写了一半的包，留下的失败包不会出现在目标目录里。
     */
    suspend fun exportZipToPublicDownloads(
        entries: List<RemoteFileEntry>,
        zipName: String,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit,
        isCancelled: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        var partial: File? = null
        val succeeded = runCatching {
            NativeAdbService.ensureConnectionResponsive()
            val plan = buildZipPlan(entries, isCancelled)
            val publicRoot = PublicDirs.transferDirectory()
            ensureDirectoryExists(publicRoot)
            val target = uniqueFile(publicRoot, zipName)
            partial = target
            target.outputStream().use { output ->
                writeZip(plan, output, onProgress, isCancelled)
            }
            partial = null
        }.isSuccess
        if (!succeeded) partial?.delete()
        succeeded
    }

    /** [exportZipToPublicDownloads] 的 SAF 版本：低版本系统无法直写公共目录时走这里。 */
    suspend fun exportZipToTree(
        context: Context,
        treeUri: Uri,
        entries: List<RemoteFileEntry>,
        zipName: String,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit,
        isCancelled: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        var partial: Uri? = null
        val succeeded = runCatching {
            NativeAdbService.ensureConnectionResponsive()
            val plan = buildZipPlan(entries, isCancelled)
            val rootDocument = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
            val target = createUniqueDocument(context, rootDocument, zipName, guessMimeType(zipName))
            partial = target
            context.contentResolver.openOutputStream(target, "w").use { output ->
                requireNotNull(output) {
                    AppRuntime.stringResource(R.string.fm_exception_cannot_write_target)
                }
                writeZip(plan, output, onProgress, isCancelled)
            }
            partial = null
        }.isSuccess
        if (!succeeded) {
            partial?.let { uri -> runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) } }
        }
        succeeded
    }

    private class ZipSource(
        val zipPath: String,
        val remotePath: String,
        val sizeBytes: Long,
        val isDirectory: Boolean,
    )

    private class ZipPlan(
        val sources: List<ZipSource>,
        val totalBytes: Long,
    )

    /** 取消导出：由进度回调抛出，穿透 pull 的同步循环回到调用方。 */
    private class ExportCancelledException : IOException("export cancelled")

    private suspend fun buildZipPlan(
        entries: List<RemoteFileEntry>,
        isCancelled: () -> Boolean,
    ): ZipPlan {
        val sources = mutableListOf<ZipSource>()
        var totalBytes = 0L
        entries.forEach { entry ->
            if (isCancelled()) throw ExportCancelledException()
            if (entry.isDirectory) {
                val snapshot = DirectorySnapshotSession.open().let { session ->
                    try {
                        session.load(entry.fullPath)
                    } finally {
                        session.close()
                    }
                }
                val zipRoot = "${entry.name}/"
                sources += ZipSource(zipRoot, "", 0L, isDirectory = true)
                snapshot.directories.sortedBy { it.length }.forEach { relativePath ->
                    sources += ZipSource("$zipRoot$relativePath/", "", 0L, isDirectory = true)
                }
                snapshot.files.forEach { relativePath ->
                    sources += ZipSource(
                        "$zipRoot$relativePath",
                        joinRemotePath(entry.fullPath, relativePath),
                        0L,
                        isDirectory = false,
                    )
                }
                totalBytes += snapshot.totalBytes ?: 0L
            } else {
                sources += ZipSource(
                    entry.name,
                    entry.fullPath,
                    entry.sizeBytes ?: 0L,
                    isDirectory = false,
                )
                totalBytes += entry.sizeBytes ?: 0L
            }
        }
        return ZipPlan(sources, totalBytes)
    }

    private suspend fun writeZip(
        plan: ZipPlan,
        output: OutputStream,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val zip = ZipOutputStream(BufferedOutputStream(output), StandardCharsets.UTF_8)
        var doneBytes = 0L
        // 大文件逐块回调会把进度刷成每帧都变，按总量 1% 的步长节流
        val progressStep = (plan.totalBytes / 100).coerceAtLeast(256L * 1024L)
        var lastReported = -1L
        plan.sources.forEach { source ->
            if (isCancelled()) throw ExportCancelledException()
            if (source.isDirectory) {
                zip.putNextEntry(ZipEntry(source.zipPath))
                zip.closeEntry()
                return@forEach
            }
            val label = source.zipPath
            onProgress(doneBytes, plan.totalBytes, label)
            lastReported = doneBytes
            zip.putNextEntry(ZipEntry(source.zipPath))
            NativeAdbService.pull(source.remotePath, zip) { chunk ->
                doneBytes += chunk
                if (isCancelled()) throw ExportCancelledException()
                if (doneBytes - lastReported >= progressStep) {
                    lastReported = doneBytes
                    onProgress(doneBytes, plan.totalBytes, label)
                }
            }
            zip.closeEntry()
        }
        zip.finish()
        zip.flush()
        onProgress(doneBytes, plan.totalBytes, "")
    }

    fun formatSummary(entry: RemoteFileEntry): String {
        val timeText = entry.modifiedAt?.format(displayTimeFormatter)
            ?: AppRuntime.stringResource(R.string.fm_unknown)
        return if (entry.isDirectory || entry.sizeBytes == null) timeText
        else "$timeText ${formatSize(entry.sizeBytes)}"
    }

    fun formatStatDetails(
        stat: RemoteFileStat,
        directorySnapshot: DirectoryDownloadSnapshot? = null,
    ): String {
        val entries = mutableListOf<Pair<String, String>>()
        entries.add(AppRuntime.stringResource(R.string.fm_stat_path) to stat.path)
        stat.typeLabel?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_type) to it) }
        (directorySnapshot?.totalBytes ?: stat.sizeBytes)
            ?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_size) to "${formatSize(it)} ($it B)") }
        stat.blocks?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_blocks) to "$it") }
        stat.ioBlockBytes?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_io_block_size) to "${it}B") }
        stat.inode?.let { entries.add("inode" to "$it") }
        stat.hardLinks?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_hard_links) to "$it") }
        if (!stat.octalMode.isNullOrBlank() || !stat.permissions.isNullOrBlank())
            entries.add(AppRuntime.stringResource(R.string.fm_stat_permissions) to "${stat.octalMode ?: "?"}/${stat.permissions ?: "?"}")
        if (stat.uid != null || stat.uidName != null)
            entries.add("Uid" to "${stat.uid ?: "?"}/${stat.uidName ?: "?"}")
        if (stat.gid != null || stat.gidName != null)
            entries.add("Gid" to "${stat.gid ?: "?"}/${stat.gidName ?: "?"}")
        stat.device?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_device) to "$it") }
        stat.deviceType?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_device_type) to "$it") }
        stat.accessTime?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_access_time) to "$it") }
        stat.modifyTime?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_modify_time) to "$it") }
        stat.changeTime?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_change_time) to "$it") }
        stat.symlinkTarget?.let { entries.add(AppRuntime.stringResource(R.string.fm_stat_link_target) to "$it") }
        directorySnapshot?.let {
            entries.add(AppRuntime.stringResource(R.string.fm_stat_directories) to "${it.directories.size}")
            entries.add(AppRuntime.stringResource(R.string.fm_stat_files) to "${it.files.size}")
        }
        return entries.joinToString(separator = "\n") { "${it.first}: ${it.second}" }
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024) {
            return "${bytes}B"
        }
        val units = listOf("K", "M", "G", "T")
        var value = bytes.toDouble()
        var index = -1
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        return "${sizeFormatter.format(value)}${units[index]}"
    }

    fun guessKind(name: String, isDirectory: Boolean, permissions: String): RemoteFileKind {
        if (isDirectory) {
            return RemoteFileKind.Directory
        }
        if (permissions.startsWith("l")) {
            return RemoteFileKind.Link
        }
        return when (name.substringAfterLast('.', "").lowercase()) {
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "svg" -> RemoteFileKind.Image

            "mp4", "mkv", "avi", "webm", "mov", "ts", "m4v" -> RemoteFileKind.Video

            "mp3", "flac", "aac", "ogg", "wav", "m4a" -> RemoteFileKind.Audio

            "zip", "rar", "7z", "tar", "gz", "xz", "tgz" -> RemoteFileKind.Archive

            "apk", "apks", "xapk" -> RemoteFileKind.Apk

            "txt", "log", "json", "jsonc", "hjson", "xml", "yml", "yaml", "toml", "md",
            "go", "kt", "java", "c", "cpp", "h", "hpp", "py", "sh", "bat",
                -> RemoteFileKind.Text

            else -> RemoteFileKind.Other
        }
    }

    fun queryDisplayName(contentResolver: ContentResolver, uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    return@use null
                }
                cursor.getString(0)
            }
    }

    fun queryDisplaySize(contentResolver: ContentResolver, uri: Uri): Long {
        return contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst() || cursor.isNull(0)) {
                    return@use 0L
                }
                cursor.getLong(0)
            } ?: 0L
    }

    fun quoteShellArg(value: String): String {
        return "'" + value.replace("'", "'\\''") + "'"
    }

    private fun parseListEntry(parentPath: String, rawLine: String): RemoteFileEntry? {
        val match = listLineRegex.matchEntire(rawLine) ?: return null
        val permissions = match.groupValues[2]
        val dateTime = runCatching {
            LocalDateTime.parse(
                "${match.groupValues[7]} ${match.groupValues[8]}",
                listTimeFormatter,
            )
        }.getOrNull()
        val nameField = match.groupValues[9]
        // "-l" 只对符号链接追加 " -> 目标"，普通文件名字里可以原样包含这串字符
        val isLink = permissions.startsWith("l")
        val rawName = if (isLink) nameField.substringBefore(" -> ") else nameField
        val symlinkTarget =
            if (isLink) {
                nameField.substringAfter(" -> ", missingDelimiterValue = "")
                    .takeIf { it.isNotBlank() }
            } else {
                null
            }
        // 名字解析失败时宁可丢掉这一项，也不能让空名字拼出父目录路径
        if (rawName.isBlank() || '/' in rawName ||
            rawName == "." || rawName == ".."
        ) {
            return null
        }
        val fullPath = joinRemotePath(parentPath, rawName)
        val isDirectory = permissions.startsWith("d")
        return RemoteFileEntry(
            inode = match.groupValues[1].toLongOrNull(),
            permissions = permissions,
            hardLinks = match.groupValues[3].toIntOrNull(),
            owner = match.groupValues[4].ifBlank { null },
            group = match.groupValues[5].ifBlank { null },
            sizeBytes = match.groupValues[6].toLongOrNull(),
            modifiedAt = dateTime,
            name = rawName,
            fullPath = fullPath,
            symlinkTarget = symlinkTarget,
            kind = guessKind(rawName, isDirectory, permissions),
            isDirectory = isDirectory,
        )
    }

    private fun parseStat(path: String, rawOutput: String): RemoteFileStat {
        var sizeBytes: Long? = null
        var blocks: Long? = null
        var ioBlockBytes: Long? = null
        var typeLabel: String? = null
        var inode: Long? = null
        var hardLinks: Int? = null
        var octalMode: String? = null
        var permissions: String? = null
        var uid: Long? = null
        var uidName: String? = null
        var gid: Long? = null
        var gidName: String? = null
        var accessTime: String? = null
        var modifyTime: String? = null
        var changeTime: String? = null
        var device: String? = null
        var deviceType: String? = null
        var symlinkTarget: String? = null
        var statPath = path

        rawOutput.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("File:") -> {
                    statPath = trimmed.removePrefix("File:").trim()
                    if (" -> " in statPath) {
                        val parts = statPath.split(" -> ", limit = 2)
                        statPath = parts[0].trim()
                        symlinkTarget = parts.getOrNull(1)?.trim()
                    }
                }

                trimmed.startsWith("Size:") -> {
                    val match =
                        Regex("""Size:\s*(\d+)\s+Blocks:\s*(\d+)\s+IO Blocks:\s*(\d+)\s+(.+)""")
                            .find(trimmed)
                    sizeBytes = match?.groupValues?.getOrNull(1)?.toLongOrNull()
                    blocks = match?.groupValues?.getOrNull(2)?.toLongOrNull()
                    ioBlockBytes = match?.groupValues?.getOrNull(3)?.toLongOrNull()
                    typeLabel = match?.groupValues?.getOrNull(4)?.trim()
                }

                trimmed.startsWith("Device:") -> {
                    val match =
                        Regex("""Device:\s*(\S+)\s+Inode:\s*(\d+)\s+Links:\s*(\d+)\s+Device type:\s*(.+)""")
                            .find(trimmed)
                    device = match?.groupValues?.getOrNull(1)
                    inode = match?.groupValues?.getOrNull(2)?.toLongOrNull()
                    hardLinks = match?.groupValues?.getOrNull(3)?.toIntOrNull()
                    deviceType = match?.groupValues?.getOrNull(4)?.trim()
                }

                trimmed.startsWith("Access: (") -> {
                    val modeMatch = Regex("""Access:\s+\(([^/]+)/([^)]+)\)""").find(trimmed)
                    octalMode = modeMatch?.groupValues?.getOrNull(1)
                    permissions = modeMatch?.groupValues?.getOrNull(2)
                    val uidMatch = Regex("""Uid:\s+\(\s*(\d+)/\s*([^)]+)\)""").find(trimmed)
                    uid = uidMatch?.groupValues?.getOrNull(1)?.toLongOrNull()
                    uidName = uidMatch?.groupValues?.getOrNull(2)?.trim()
                    val gidMatch = Regex("""Gid:\s+\(\s*(\d+)/\s*([^)]+)\)""").find(trimmed)
                    gid = gidMatch?.groupValues?.getOrNull(1)?.toLongOrNull()
                    gidName = gidMatch?.groupValues?.getOrNull(2)?.trim()
                }

                trimmed.startsWith("Access:") -> accessTime = trimmed.removePrefix("Access:").trim()
                trimmed.startsWith("Modify:") -> modifyTime = trimmed.removePrefix("Modify:").trim()
                trimmed.startsWith("Change:") -> changeTime = trimmed.removePrefix("Change:").trim()
            }
        }

        return RemoteFileStat(
            path = statPath,
            name = statPath.substringAfterLast('/'),
            typeLabel = typeLabel,
            sizeBytes = sizeBytes,
            blocks = blocks,
            ioBlockBytes = ioBlockBytes,
            inode = inode,
            hardLinks = hardLinks,
            octalMode = octalMode,
            permissions = permissions,
            uid = uid,
            uidName = uidName,
            gid = gid,
            gidName = gidName,
            accessTime = accessTime,
            modifyTime = modifyTime,
            changeTime = changeTime,
            device = device,
            deviceType = deviceType,
            symlinkTarget = symlinkTarget,
            rawOutput = rawOutput.trim(),
        )
    }

    private fun joinRemotePath(parent: String, child: String): String {
        val normalizedParent = parent.trimEnd('/').ifBlank { "/" }
        val normalizedChild = child.trimStart('/')
        return when (normalizedParent) {
            "/" -> "/$normalizedChild"
            else -> "$normalizedParent/$normalizedChild"
        }
    }

    private fun pathForListCommand(path: String): String {
        val normalized = path.trimEnd('/').ifBlank { "/" }
        return if (normalized == "/") {
            normalized
        } else {
            "$normalized/."
        }
    }

    private fun guessMimeType(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    private fun ensureDirectoryExists(directory: File?) {
        requireNotNull(directory) { AppRuntime.stringResource(R.string.fm_exception_directory_not_found) }
        if (directory.exists()) {
            require(directory.isDirectory) { "${AppRuntime.stringResource(R.string.fm_exception_not_directory)}: ${directory.absolutePath}" }
            return
        }
        if (!directory.mkdirs()) {
            throw IOException("${AppRuntime.stringResource(R.string.fm_exception_cannot_create_dir)}: ${directory.absolutePath}")
        }
    }

    private fun uniqueFile(directory: File, fileName: String): File {
        val baseName = fileName.substringBeforeLast('.', fileName)
        val extension = fileName.substringAfterLast('.', "")
        var candidate = File(directory, fileName)
        var index = 1
        while (candidate.exists()) {
            val suffix = " ($index)"
            candidate = if (extension.isBlank() || baseName == fileName) {
                File(directory, "$fileName$suffix")
            } else {
                File(directory, "$baseName$suffix.$extension")
            }
            index++
        }
        return candidate
    }

    private fun uniqueDirectory(parent: File, baseName: String): File {
        var candidate = File(parent, baseName)
        var index = 1
        while (candidate.exists()) {
            candidate = File(parent, "$baseName ($index)")
            index++
        }
        return candidate
    }

    private fun createUniqueDirectoryDocument(
        context: Context,
        parentDocument: Uri,
        baseName: String,
    ): Uri {
        var name = baseName
        var index = 1
        while (
            findChildDocument(
                context,
                parentDocument,
                name,
                DocumentsContract.Document.MIME_TYPE_DIR,
            ) != null
        ) {
            name = "$baseName ($index)"
            index++
        }
        return DocumentsContract.createDocument(
            context.contentResolver,
            parentDocument,
            DocumentsContract.Document.MIME_TYPE_DIR,
            name,
        ) ?: throw IOException("${AppRuntime.stringResource(R.string.fm_exception_cannot_create_dir)}: $name")
    }

    private fun createUniqueDocument(
        context: Context,
        parentDocument: Uri,
        baseName: String,
        mimeType: String,
    ): Uri {
        val fileBase = baseName.substringBeforeLast('.', baseName)
        val extension = baseName.substringAfterLast('.', "")
        var candidate = baseName
        var index = 1
        while (findChildDocument(context, parentDocument, candidate, mimeType) != null) {
            candidate =
                if (extension.isBlank() || fileBase == baseName) "$baseName ($index)"
                else "$fileBase ($index).$extension"
            index++
        }
        return DocumentsContract.createDocument(
            context.contentResolver,
            parentDocument,
            mimeType,
            candidate,
        ) ?: throw IOException("${AppRuntime.stringResource(R.string.fm_exception_cannot_create_file)}: $candidate")
    }

    private fun ensureTreeDirectory(
        context: Context,
        rootDocument: Uri,
        relativePath: String,
        createdDirectories: MutableList<Uri>? = null,
    ): Uri {
        var current = rootDocument
        if (relativePath.isBlank()) return current
        relativePath.split('/')
            .filter { it.isNotBlank() }
            .forEach { segment ->
                val existing = findChildDocument(
                    context,
                    current,
                    segment,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                )
                current = existing ?: run {
                    val created = DocumentsContract.createDocument(
                        context.contentResolver,
                        current,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        segment,
                    ) ?: throw IOException("${AppRuntime.stringResource(R.string.fm_exception_cannot_create_dir)}: $segment")
                    createdDirectories?.add(created)
                    created
                }
            }
        return current
    }

    private fun findChildDocument(
        context: Context,
        parentDocument: Uri,
        displayName: String,
        mimeType: String,
    ): Uri? {
        val parentId = DocumentsContract.getDocumentId(parentDocument)
        val childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(parentDocument, parentId)
        val resolver = context.contentResolver
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val childDisplayName = cursor.getString(1)
                val childMimeType = cursor.getString(2)
                if (childDisplayName == displayName && childMimeType == mimeType) {
                    return DocumentsContract.buildDocumentUriUsingTree(
                        parentDocument,
                        cursor.getString(0),
                    )
                }
            }
        }
        return null
    }
}

/**
 * 在已占用的名字里生成不冲突的名字：在最后一个扩展名之前插入 ` (n)`，
 * 隐藏文件（点开头且无其他点）把整个名字当主名。纯函数，便于单测。
 */
internal fun uniqueName(existing: Set<String>, name: String): String {
    if (name !in existing) return name
    val dot = name.lastIndexOf(".")
    val stem = if (dot > 0) name.substring(0, dot) else name
    val extension = if (dot > 0) name.substring(dot) else ""
    var index = 1
    while (true) {
        val candidate = "$stem ($index)$extension"
        if (candidate !in existing) return candidate
        index += 1
    }
}

class DirectorySnapshotSession private constructor(
    private val shellSession: InteractiveShellSession,
): Closeable {
    suspend fun load(path: String): DirectoryDownloadSnapshot {
        val normalizedPath = path.trimEnd('/').ifBlank { "/" }
        val totalBytes = parseDuBytes(
            shellSession.execute("du -sb ${FileManagerService.quoteShellArg(normalizedPath)}"),
        )

        val directories = relativePaths(
            shellSession.execute("find ${FileManagerService.quoteShellArg(normalizedPath)} -type d"),
            normalizedPath,
        )
        val files = relativePaths(
            shellSession.execute("find ${FileManagerService.quoteShellArg(normalizedPath)} -type f"),
            normalizedPath,
        )

        return DirectoryDownloadSnapshot(
            remoteRootPath = normalizedPath,
            totalBytes = totalBytes,
            directories = directories,
            files = files,
        )
    }

    suspend fun interrupt() {
        shellSession.interrupt()
        close()
    }

    override fun close() {
        shellSession.close()
    }

    companion object {
        suspend fun open(): DirectorySnapshotSession {
            return DirectorySnapshotSession(InteractiveShellSession.open())
        }

        private fun parseDuBytes(output: String): Long? {
            return output.lineSequence()
                .map(String::trim).firstNotNullOfOrNull { line ->
                    Regex("""^(\d+)(?:\s+.*)?$""")
                        .find(line)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.toLongOrNull()
                }
        }

        /**
         * find 的输出按根目录裁剪成相对路径。
         *
         * 交互式 shell 会把输入的命令与提示符一起回显，回显行同样带换行，
         * 只保留落在根目录下的行，回显与提示符就不会被当成条目名。
         */
        private fun relativePaths(output: String, root: String): List<String> {
            val prefix = root.trimEnd('/') + "/"
            return output.lineSequence()
                .map { it.removeSuffix("\r") }
                .filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix) }
                .filter { it.isNotEmpty() }
                .toList()
        }
    }
}

private class InteractiveShellSession private constructor(
    private val stream: AdbSocketStream,
): Closeable {
    private val mutex = Mutex()
    // 跨块的多字节 UTF-8 字符会在块边界截断成 U+FFFD，这里用常驻的字符流解码器
    private val reader = InputStreamReader(stream.inputStream, StandardCharsets.UTF_8)

    suspend fun execute(command: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val marker = "__SCRCPY_FILEMANAGER_${System.nanoTime()}__"
            val commandBytes = buildString {
                append("(")
                append(command)
                append(")\n")
                append("printf '\\n")
                append(marker)
                append(":%d\\n' $?\n")
            }.toByteArray(StandardCharsets.UTF_8)
            stream.outputStream.write(commandBytes)
            stream.outputStream.flush()
            val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
            val watchdog = launch {
                delay(SNAPSHOT_COMMAND_TIMEOUT_MS)
                timedOut.set(true)
                stream.close()
            }
            // 协程取消唤不醒阻塞的 reader.read：在任务结束时直接关流，让读操作立刻返回
            val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) stream.close()
            }
            try {
                readUntilMarker(marker)
            } catch (error: IOException) {
                if (timedOut.get()) {
                    throw IOException(
                        AppRuntime.stringResource(R.string.fm_exception_remote_shell_timeout),
                    )
                }
                throw error
            } finally {
                cancellationHandle?.dispose()
                watchdog.cancel()
            }
        }
    }

    suspend fun interrupt() = withContext(Dispatchers.IO) {
        runCatching {
            stream.outputStream.write(byteArrayOf(3))
            stream.outputStream.flush()
        }
    }

    override fun close() {
        runCatching { stream.close() }
    }

    private fun readUntilMarker(marker: String): String {
        val builder = StringBuilder()
        val buffer = CharArray(4096)
        val markerPrefix = "\n$marker:"

        while (true) {
            val count = reader.read(buffer)
            if (count <= 0)
                throw IOException(AppRuntime.stringResource(R.string.fm_exception_remote_shell_closed))

            builder.append(buffer, 0, count)
            val markerStart = builder.indexOf(markerPrefix)
            if (markerStart >= 0) {
                val markerEnd = builder.indexOf("\n", markerStart + markerPrefix.length)
                if (markerEnd >= 0) {
                    val statusText =
                        builder.substring(markerStart + markerPrefix.length, markerEnd).trim()
                    val status = statusText.toIntOrNull() ?: 1
                    val output = builder.substring(0, markerStart).trimEnd('\r', '\n')
                    if (status != 0) {
                        throw IOException(output.ifBlank { "${AppRuntime.stringResource(R.string.fm_exception_command_failed)} ($status)" })
                    }
                    return output
                }
            }
        }
    }

    companion object {
        suspend fun open(): InteractiveShellSession {
            return withContext(Dispatchers.IO) {
                InteractiveShellSession(NativeAdbService.openShellStream(""))
            }
        }
    }
}
