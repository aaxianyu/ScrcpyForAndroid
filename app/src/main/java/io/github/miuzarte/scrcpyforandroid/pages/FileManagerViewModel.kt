package io.github.miuzarte.scrcpyforandroid.pages

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.appmanager.data.TransferPhase
import io.github.miuzarte.scrcpyforandroid.appmanager.data.TransferProgress
import io.github.miuzarte.scrcpyforandroid.nativecore.NativeAdbService
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.FilePreview
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.PreviewLaunch
import io.github.miuzarte.scrcpyforandroid.services.*
import io.github.miuzarte.scrcpyforandroid.storage.BundleSyncDelegate
import io.github.miuzarte.scrcpyforandroid.storage.Storage.appSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

private const val ROOT_REMOTE_PATH = "/"
private const val INITIAL_REMOTE_PATH = "/storage/emulated/0"

internal enum class FileManagerSortField { NAME, SIZE, TIME, EXTENSION }

internal data class FileManagerScrollPosition(val index: Int, val offset: Int)

/** 目标目录浮层的内容：操作类型、本次选中的条目、起始根目录。 */
internal data class FileDestinationPickerState(
    val kind: FileOpKind,
    val entries: List<RemoteFileEntry>,
    val rootPath: String,
)

internal sealed interface PendingTreeDownload {
    data class File(val remotePath: String, val fileName: String): PendingTreeDownload
    data class Directory(val snapshot: DirectoryDownloadSnapshot): PendingTreeDownload
    data class Zip(
        val entries: List<RemoteFileEntry>,
        val zipName: String,
    ): PendingTreeDownload
}

/** 导出到用户所选目录的结果；单文件成功时带回新建文档，供上层给出「安装/打开」。 */
internal data class TreeSaveResult(val saved: Boolean, val uri: Uri? = null)

/**
 * 单文件导出成功后的产物：按扩展名决定交给安装器还是系统打开方式。
 *
 * [file] 是直写 Download/Scrcpy 的落盘文件，[uri] 是用户自选目录里新建的文档，两者只会有其一。
 */
internal data class ExportedFileTarget(
    val fileName: String,
    @StringRes val messageRes: Int,
    val file: File? = null,
    val uri: Uri? = null,
)

internal class FileManagerViewModel: ViewModel() {

    private val asBundleSync = BundleSyncDelegate(
        sharedFlow = appSettings.bundleState,
        save = { appSettings.saveBundle(it) },
        scope = viewModelScope,
    )
    private val asBundle = asBundleSync.value

    private val _currentPath = MutableStateFlow(INITIAL_REMOTE_PATH)
    val currentPath: StateFlow<String> = _currentPath.asStateFlow()

    private val _deviceEpoch = MutableStateFlow(0)

    /** 换设备时自增：路径没变也要重新加载，文件页以此作为加载信号。 */
    val deviceEpoch: StateFlow<Int> = _deviceEpoch.asStateFlow()

    private var activeDeviceAddress: String? = null
    private var deviceSwitchJob: Job? = null

    private val _deviceConnected = MutableStateFlow(AppRuntime.currentDeviceAddress.value != null)

    /** 设备是否连着：断开置 false，刷新失败与空列表据此显示断开提示。 */
    val deviceConnected: StateFlow<Boolean> = _deviceConnected.asStateFlow()

    /** 本次断开是否已弹过 snackbar；重连时复位，保证一次断开只提示一次。 */
    private val _disconnectNoticeShown = AtomicBoolean(false)

    /** 换设备时立即自增（早于探测完成）：在途的旧设备加载结果不能回填新设备缓存。 */
    private var deviceGeneration = 0

    /** 探测期间用户已手动导航：探测结果不再覆盖用户选的路径。 */
    private var userNavigatedDuringProbe = false

    private fun markUserNavigation() {
        if (deviceSwitchJob?.isActive == true) userNavigatedDuringProbe = true
    }

    internal data class BreadcrumbState(
        val stack: List<String>,
        val highlightIndex: Int,
    )

    // 面包屑只描述当前路径：向上返回后，离开的目录不再留在轨迹里。
    // 换设备清历史后若探测路径与旧路径相同，_currentPath 不会发射，所以把 deviceEpoch 也并入触发源。
    val breadcrumbState: StateFlow<BreadcrumbState> = combine(_currentPath, _deviceEpoch) { current, _ ->
        val stack = buildBreadcrumbPaths(current)
        BreadcrumbState(stack = stack, highlightIndex = stack.lastIndex)
    }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            BreadcrumbState(
                buildBreadcrumbPaths(INITIAL_REMOTE_PATH),
                buildBreadcrumbPaths(INITIAL_REMOTE_PATH).lastIndex,
            ),
        )

    val canNavigateUp: StateFlow<Boolean> = _currentPath
        .map { it != ROOT_REMOTE_PATH }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            false,
        )

    private val _directoryCache = MutableStateFlow<Map<String, List<RemoteFileEntry>>>(emptyMap())
    val directoryCache: StateFlow<Map<String, List<RemoteFileEntry>>> =
        _directoryCache.asStateFlow()

    val cachedEntries: StateFlow<List<RemoteFileEntry>?> = combine(
        _directoryCache, currentPath,
    ) { cache, path -> cache[path] }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            null,
        )

    val sortField: StateFlow<FileManagerSortField> = asBundle
        .map {
            runCatching { FileManagerSortField.valueOf(it.fileManagerSortBy) }.getOrDefault(
                FileManagerSortField.NAME,
            )
        }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            FileManagerSortField.NAME,
        )
    val sortDescending: StateFlow<Boolean> = asBundle
        .map { it.fileManagerSortDescending }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            false,
        )

    val displayedEntries: StateFlow<List<RemoteFileEntry>> = combine(
        cachedEntries, sortField, sortDescending,
    ) { entries, field, descending ->
        sortEntries(entries.orEmpty(), field, descending)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        emptyList(),
    )

    private val _directoryScrollCache =
        MutableStateFlow(emptyMap<String, FileManagerScrollPosition>())
    val directoryScrollCache: StateFlow<Map<String, FileManagerScrollPosition>> =
        _directoryScrollCache.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _errorText = MutableStateFlow<String?>(null)
    val errorText: StateFlow<String?> = _errorText.asStateFlow()

    private val _showDetailsSheet = MutableStateFlow(false)
    val showDetailsSheet: StateFlow<Boolean> = _showDetailsSheet.asStateFlow()

    private val _showRawDetails = MutableStateFlow(false)
    val showRawDetails: StateFlow<Boolean> = _showRawDetails.asStateFlow()

    private val _detailLoading = MutableStateFlow(false)
    val detailLoading: StateFlow<Boolean> = _detailLoading.asStateFlow()

    private val _selectedEntry = MutableStateFlow<RemoteFileEntry?>(null)
    val selectedEntry: StateFlow<RemoteFileEntry?> = _selectedEntry.asStateFlow()

    private val _selectedStat = MutableStateFlow<RemoteFileStat?>(null)
    val selectedStat: StateFlow<RemoteFileStat?> = _selectedStat.asStateFlow()

    private val _selectedTargetStat = MutableStateFlow<RemoteFileStat?>(null)
    val selectedTargetStat: StateFlow<RemoteFileStat?> = _selectedTargetStat.asStateFlow()

    private val _selectedSnapshot = MutableStateFlow<DirectoryDownloadSnapshot?>(null)
    val selectedSnapshot: StateFlow<DirectoryDownloadSnapshot?> = _selectedSnapshot.asStateFlow()

    private var activeSnapshotSession: DirectorySnapshotSession? = null

    /** 详情请求令牌：关闭或换条目后，旧请求的统计与快照不能再写回。 */
    private var detailRequest = 0

    private val _pendingTreeDownload = MutableStateFlow<PendingTreeDownload?>(null)
    val pendingTreeDownload: StateFlow<PendingTreeDownload?> = _pendingTreeDownload.asStateFlow()

    /** 单文件导出的产物：被取走后清空，状态恢复时不重放一次提示。 */
    private val _exportedFileTarget = MutableStateFlow<ExportedFileTarget?>(null)
    val exportedFileTarget: StateFlow<ExportedFileTarget?> = _exportedFileTarget.asStateFlow()

    /** 多选态：长按条目进入，批量动作结束、切换目录或换设备时退出。 */
    private val _selectionMode = MutableStateFlow(false)
    val selectionMode: StateFlow<Boolean> = _selectionMode.asStateFlow()

    /** 选中条目按完整路径记账：列表刷新后路径不存在的选中项自然失效，顺序仍按列表。 */
    private val _selectedPaths = MutableStateFlow<Set<String>>(emptySet())
    val selectedPaths: StateFlow<Set<String>> = _selectedPaths.asStateFlow()

    val selectedEntries: StateFlow<List<RemoteFileEntry>> = combine(
        displayedEntries, _selectedPaths,
    ) { entries, selected -> entries.filter { it.fullPath in selected } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _ioProgress = MutableStateFlow(TransferProgress())
    val ioProgress: StateFlow<TransferProgress> = _ioProgress.asStateFlow()

    /** 导入/导出取消标志：只在单次传输内有效，开始新传输时复位。 */
    private var ioCancelled = false

    /** 单次导入/导出的令牌：换设备或开始新任务后，旧任务的进度与结束回调都不能再写全局状态。 */
    private var ioRequest = 0
    private var activeIoJob: Job? = null

    /** 预览件拉取进度：拉完交给系统「打开方式」，清理由 [FilePreview] 负责。 */
    private val _previewProgress = MutableStateFlow(TransferProgress())
    val previewProgress: StateFlow<TransferProgress> = _previewProgress.asStateFlow()

    /** 预览取消标志：取消后不留暂存件，也不拉起外部应用。 */
    private var previewCancelled = false
    private var previewJob: Job? = null
    private var previewRequest = 0

    /** 待启动的预览意图：界面启动后由 [consumePendingPreview] 清空，避免重组时重复打开。 */
    private val _pendingPreview = MutableStateFlow<PreviewLaunch?>(null)
    val pendingPreview: StateFlow<PreviewLaunch?> = _pendingPreview.asStateFlow()

    fun consumePendingPreview() {
        _pendingPreview.value = null
    }

    /** 目标目录浮层：批量移动/复制的目标选择，确认后交给 [startTransfer]。 */
    private val _destinationPicker = MutableStateFlow<FileDestinationPickerState?>(null)
    val destinationPicker: StateFlow<FileDestinationPickerState?> = _destinationPicker.asStateFlow()

    private val _transferProgress = MutableStateFlow(FileTransferProgress())
    val transferProgress: StateFlow<FileTransferProgress> = _transferProgress.asStateFlow()

    private val _pendingConflict = MutableStateFlow<PendingConflict?>(null)
    val pendingConflict: StateFlow<PendingConflict?> = _pendingConflict.asStateFlow()

    private var transferJob: Job? = null
    private var transferCancelled = false

    /** 「应用至全部」的选择只对本次批量操作有效。 */
    private var appliedConflictAction: ConflictAction? = null

    /** 目标目录浮层的起始根：本设备探测到的主外部存储，换设备后重新探测。 */
    private var transferRootPath = INITIAL_REMOTE_PATH

    fun enterSelection(entry: RemoteFileEntry) {
        _selectionMode.value = true
        _selectedPaths.value = setOf(entry.fullPath)
    }

    fun toggleSelection(entry: RemoteFileEntry) {
        _selectedPaths.update { selected ->
            if (entry.fullPath in selected) selected - entry.fullPath else selected + entry.fullPath
        }
    }

    fun toggleSelectAll() {
        val all = displayedEntries.value
        val selected = _selectedPaths.value
        _selectedPaths.value = if (all.isNotEmpty() && all.all { it.fullPath in selected }) {
            emptySet()
        } else {
            all.mapTo(LinkedHashSet()) { it.fullPath }
        }
    }

    fun exitSelection() {
        _selectionMode.value = false
        _selectedPaths.value = emptySet()
    }

    init {
        asBundleSync.start()
        // 下拉刷新属于发起时的目录：路径一变就收起，旧请求迟到不能把刷新态留在 true
        viewModelScope.launch { _currentPath.drop(1).collect { _isRefreshing.value = false } }
        viewModelScope.launch {
            // StateFlow 本身只发射变化过的值：断开置 null、重连置回地址，两次都会到达这里
            AppRuntime.currentDeviceAddress.collect { address ->
                _deviceConnected.value = address != null
                if (address == null) {
                    // 断开：保留列表内容，重连同一设备时再静默重载
                    _isRefreshing.value = false
                } else {
                    onDeviceAvailable(address)
                }
            }
        }
    }

    override fun onCleared() {
        clearDetailsInternal()
        runBlocking(Dispatchers.IO) { asBundleSync.flush() }
    }

    /**
     * 连上设备：地址没变说明是断开后重连，静默重载当前目录；换设备走 [onDeviceChanged]。
     */
    private fun onDeviceAvailable(address: String) {
        if (address != activeDeviceAddress) {
            onDeviceChanged(address)
            return
        }
        // 重连时撤掉断开提示；有缓存时无加载态，但仍重新拉取一次
        _errorText.value = null
        _disconnectNoticeShown.set(false)
        viewModelScope.launch { reloadCurrentDirectory(force = true) }
    }

    /**
     * 换设备：清掉上一台设备的目录缓存、位置与详情，问出新设备的主外部存储，再让页面重新加载。
     * 预热结果可用时直接采用它，不再探测。同一地址重连不会走到这里，由 [onDeviceAvailable] 处理。
     */
    private fun onDeviceChanged(address: String) {
        if (address == activeDeviceAddress) return
        activeDeviceAddress = address
        deviceGeneration += 1
        userNavigatedDuringProbe = false
        _directoryCache.value = emptyMap()
        _directoryScrollCache.value = emptyMap()
        _errorText.value = null
        _disconnectNoticeShown.set(false)
        _isRefreshing.value = false
        _loading.value = true
        detailRequest++
        previewCancelled = true
        previewRequest++
        previewJob?.cancel()
        _previewProgress.value = TransferProgress()
        clearDetailsInternal()
        _showDetailsSheet.value = false
        // 待 SAF 消费的下载请求绑定旧设备的路径/快照，不能带到新设备上执行。
        _pendingTreeDownload.value = null
        transferJob?.cancel()
        transferCancelled = false
        _transferProgress.value = FileTransferProgress()
        ioRequest++
        ioCancelled = true
        activeIoJob?.cancel()
        activeIoJob = null
        _ioProgress.value = TransferProgress()
        _pendingConflict.value?.deferred?.complete(ConflictDecision(ConflictAction.SKIP, false))
        _pendingConflict.value = null
        _destinationPicker.value = null
        transferRootPath = INITIAL_REMOTE_PATH
        exitSelection()
        deviceSwitchJob?.cancel()
        // 连接后预热的首个目录直接可用：首次进入文件页不必再等一次探测加一次 ls
        val preloaded = FileManagerPreload.consume(address)
        if (preloaded != null) {
            val startPath = normalizePath(preloaded.path)
            transferRootPath = startPath
            _directoryCache.value = mapOf(startPath to preloaded.entries)
            _currentPath.value = startPath
            _loading.value = false
            _deviceEpoch.update { it + 1 }
            return
        }
        deviceSwitchJob = viewModelScope.launch {
            val startPath = normalizePath(FileManagerService.resolveInitialDirectory())
            if (activeDeviceAddress != address) return@launch
            transferRootPath = startPath
            if (!userNavigatedDuringProbe) {
                _currentPath.value = startPath
            }
            _deviceEpoch.update { it + 1 }
        }
    }

    fun navigateUp(): Boolean {
        val current = _currentPath.value
        if (current == ROOT_REMOTE_PATH) return false
        exitSelection()
        markUserNavigation()
        // 内部存储根在文件系统里挂在 /storage/emulated 下，往上一层取它的父目录而不是路径字面上的上级
        val parent = if (current == internalStorageRoot(current)) {
            INTERNAL_STORAGE_PARENT
        } else {
            normalizePath(current.substringBeforeLast('/', ""))
        }
        _currentPath.value = parent
        return true
    }

    fun jumpToPath(rawPath: String) {
        exitSelection()
        markUserNavigation()
        val normalized = normalizePath(rawPath)
        _currentPath.value = normalized
    }

    /**
     * 跳转路径弹窗的确认：先确认目标存在且是目录再换目录。
     * 直接换到不存在的路径只会显示空目录，用户看不出是走错了。
     */
    fun submitJumpPath(rawPath: String, onDone: (failure: String?) -> Unit) {
        val normalized = normalizePath(rawPath)
        val generation = deviceGeneration
        viewModelScope.launch {
            val result = runCatching { FileManagerService.stat(normalized) }
            withContext(Dispatchers.Main) {
                if (generation != deviceGeneration) {
                    onDone(null)
                    return@withContext
                }
                result.onSuccess { stat ->
                    if (isDirectoryStat(stat)) {
                        jumpToPath(normalized)
                        onDone(null)
                    } else {
                        onDone(AppRuntime.stringResource(R.string.fm_snack_jump_not_dir))
                    }
                }.onFailure { error ->
                    onDone(
                        AppRuntime.stringResource(
                            R.string.fm_snack_jump_failed,
                            error.message ?: error.javaClass.simpleName,
                        ),
                    )
                }
            }
        }
    }

    private fun pushPath(path: String) {
        exitSelection()
        markUserNavigation()
        _currentPath.value = path
    }

    fun openEntry(entry: RemoteFileEntry) {
        when {
            entry.isDirectory -> {
                pushPath(normalizePath(entry.fullPath))
            }

            entry.kind == RemoteFileKind.Link || entry.symlinkTarget != null -> {
                viewModelScope.launch {
                    val generation = deviceGeneration
                    val targetPath = resolveLinkTarget(entry)
                    if (generation != deviceGeneration) return@launch
                    if (targetPath == null) {
                        AppRuntime.snackbar(R.string.fm_snack_link_unavailable)
                        return@launch
                    }
                    val result = runCatching { FileManagerService.stat(targetPath) }
                    withContext(Dispatchers.Main) {
                        if (generation != deviceGeneration) return@withContext
                        result.onSuccess { targetStat ->
                            if (isDirectoryStat(targetStat)) jumpToPath(targetPath)
                            else AppRuntime.snackbar(R.string.fm_snack_not_dir)
                        }.onFailure { error ->
                            AppRuntime.snackbar(
                                R.string.fm_snack_link_read_failed,
                                error.message ?: error.javaClass.simpleName,
                            )
                        }
                    }
                }
            }

            else -> showEntryDetails(entry)
        }
    }

    suspend fun reloadCurrentDirectory(force: Boolean) {
        val path = currentPath.value
        val generation = deviceGeneration
        val cached = _directoryCache.value[path]
        if (!force && cached != null) return
        _loading.value = cached == null
        _errorText.value = null
        val result = try {
            Result.success(FileManagerService.listDirectory(path))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }
        // 快速换目录时旧请求已被取消：迟到的结果不能清掉新请求的加载态或写错误
        if (generation != deviceGeneration || _currentPath.value != path) return
        _loading.value = false
        _isRefreshing.value = false
        result.onSuccess { entries ->
            _directoryCache.update { cache -> cache + (path to entries) }
            val visible = entries.mapTo(HashSet()) { it.fullPath }
            _selectedPaths.update { selected -> selected.filterTo(LinkedHashSet()) { it in visible } }
        }
            .onFailure { error ->
                // 链路已死就按断开处理：健康检查约 3 秒才更新 deviceConnected，等它会让首条
                // 反馈变成技术性错误文案
                val disconnected = !_deviceConnected.value || !NativeAdbService.isTransportAlive()
                if (disconnected) {
                    _deviceConnected.value = false
                    _errorText.value = AppRuntime.stringResource(R.string.fm_device_disconnected)
                    // 一次断开只提示一次，避免每次下拉都弹
                    if (_disconnectNoticeShown.compareAndSet(false, true)) {
                        AppRuntime.snackbar(R.string.fm_snack_device_disconnected)
                    }
                } else {
                    _errorText.value = error.message ?: error.javaClass.simpleName
                }
            }
    }

    /**
     * 操作成功后重载当前目录。条目已从缓存里摘掉，列表内容只差设备端的真实顺序；
     * 走 [_isRefreshing] 会让下拉刷新头展开，把控件的整张列表往下推再弹回来。
     */
    private fun refreshListAfterOperation() {
        viewModelScope.launch { reloadCurrentDirectory(force = true) }
    }

    fun createFolder(folderName: String, onDone: (failure: String?) -> Unit = {}) {
        val name = folderName.trim()
        if (name.isBlank()) {
            onDone(AppRuntime.stringResource(R.string.fm_snack_folder_name_empty))
            return
        }
        if (name.contains("/")) {
            onDone(AppRuntime.stringResource(R.string.fm_snack_folder_name_invalid))
            return
        }
        viewModelScope.launch {
            val path = currentPath.value
            val generation = deviceGeneration
            val result = runCatching {
                FileManagerService.createDirectory(path, name)
            }
            withContext(Dispatchers.Main) {
                // 过期结果也要回调，否则提交态没人复位，弹窗再也关不掉
                if (generation != deviceGeneration) {
                    onDone(null)
                    return@withContext
                }
                result.onSuccess {
                    AppRuntime.snackbar(R.string.fm_snack_folder_created)
                    refreshListAfterOperation()
                    onDone(null)
                }.onFailure { error ->
                    onDone(
                        if (error is RemotePathExistsException) {
                            AppRuntime.stringResource(R.string.fm_snack_folder_exists)
                        } else {
                            AppRuntime.stringResource(
                                R.string.fm_snack_create_failed,
                                error.message ?: error.javaClass.simpleName,
                            )
                        },
                    )
                }
            }
        }
    }

    fun openDestinationPicker(kind: FileOpKind) {
        val entries = selectedEntries.value
        if (entries.isEmpty()) return
        _destinationPicker.value = FileDestinationPickerState(kind, entries, transferRootPath)
    }

    fun dismissDestinationPicker() {
        _destinationPicker.value = null
    }

    /**
     * 在 [dirPath] 里新建文件夹。失败原因交给 [onDone] 显示在新建弹窗里：
     * 提示条落在浮层底部，会被弹窗所在的窗口盖住。
     */
    fun createFolderIn(dirPath: String, rawName: String, onDone: (failure: String?) -> Unit) {
        val name = rawName.trim()
        if (name.isBlank()) {
            onDone(AppRuntime.stringResource(R.string.fm_snack_folder_name_empty))
            return
        }
        if (name.contains("/")) {
            onDone(AppRuntime.stringResource(R.string.fm_snack_folder_name_invalid))
            return
        }
        viewModelScope.launch {
            val generation = deviceGeneration
            val result = runCatching { FileManagerService.createDirectory(dirPath, name) }
            withContext(Dispatchers.Main) {
                if (generation != deviceGeneration) {
                    onDone(null)
                    return@withContext
                }
                result.onSuccess {
                    AppRuntime.snackbar(R.string.fm_snack_folder_created)
                    _directoryCache.update { it - normalizePath(dirPath) }
                    onDone(null)
                }.onFailure { error ->
                    onDone(
                        if (error is RemotePathExistsException) {
                            AppRuntime.stringResource(R.string.fm_snack_folder_exists)
                        } else {
                            AppRuntime.stringResource(
                                R.string.fm_snack_create_failed,
                                error.message ?: error.javaClass.simpleName,
                            )
                        },
                    )
                }
            }
        }
    }

    fun resolveConflict(action: ConflictAction, applyToAll: Boolean) {
        val pending = _pendingConflict.value ?: return
        _pendingConflict.value = null
        if (pending.deferred.isActive) pending.deferred.complete(ConflictDecision(action, applyToAll))
    }

    /** 中断正在跑的批量操作（移动、复制、删除）：当前项做完后停下，已完成的项不回退。 */
    fun cancelTransfer() {
        transferCancelled = true
    }

    /**
     * 把选中的条目移动/复制到 [rawTargetDir]。逐项执行，重名时按冲突弹窗的回答处理；
     * 目标落在选中条目的自身或子目录里会形成环，开跑前直接拒绝。
     */
    fun startTransfer(kind: FileOpKind, rawTargetDir: String) {
        val request = _destinationPicker.value ?: return
        val entries = request.entries
        if (entries.isEmpty()) return
        val targetDir = normalizePath(rawTargetDir)
        val canonicalTarget = canonicalStoragePath(targetDir)
        if (kind == FileOpKind.MOVE && canonicalTarget == canonicalStoragePath(_currentPath.value)) {
            AppRuntime.snackbar(R.string.fm_snack_already_here)
            return
        }
        val insideSource = entries.any { entry ->
            val source = canonicalStoragePath(entry.fullPath)
            canonicalTarget == source || canonicalTarget.startsWith("$source/")
        }
        if (insideSource) {
            AppRuntime.snackbar(R.string.fm_snack_target_inside_source)
            return
        }
        _destinationPicker.value = null
        transferJob?.cancel()
        transferCancelled = false
        appliedConflictAction = null
        val generation = deviceGeneration
        val sourceDirectory = normalizePath(_currentPath.value)
        transferJob = viewModelScope.launch {
            // 内部存储的多个写法（/sdcard、/storage/self/primary 等）指向同一目录，字面比较看不出
            // 「移进自己的子目录」；用设备端解析出的真实路径再判一次
            val realTarget = runCatching { FileManagerService.realPath(targetDir) }
                .getOrDefault(targetDir)
            val realSourceDirectory = runCatching {
                FileManagerService.realPath(sourceDirectory)
            }.getOrDefault(sourceDirectory)
            // 目录与符号链接都可能解析到包含目标的位置；普通文件不必逐项解析真实路径
            val insideRealSource = entries.any { entry ->
                if (!entry.isDirectory && entry.symlinkTarget == null) return@any false
                val realSource = runCatching { FileManagerService.realPath(entry.fullPath) }
                    .getOrDefault(entry.fullPath)
                realTarget == realSource || realTarget.startsWith("$realSource/")
            }
            if (insideRealSource) {
                AppRuntime.snackbar(R.string.fm_snack_target_inside_source)
                return@launch
            }
            val existing = runCatching { FileManagerService.listNames(targetDir).toMutableSet() }
                .getOrElse { error ->
                    AppRuntime.snackbar(
                        R.string.fm_snack_transfer_failed,
                        error.message ?: error.javaClass.simpleName,
                    )
                    return@launch
                }
            var succeeded = 0
            var skipped = 0
            var failed = 0
            // 批量失败时把第一条原因带进提示，只有数量看不出为什么没成功
            var firstError: String? = null
            // 已搬走的源条目：结束后从缓存的源列表里摘掉，刷新期间列表不整体重建
            val movedSources = HashSet<String>()
            // 单项操作要用落地后的名字报结果（冲突选择重命名时名字会变）
            var landedName = entries.first().name
            // 冲突里按替换、重命名处理掉的项数：单项提示据此说明实际动作
            var replacedCount = 0
            var renamedCount = 0
            _transferProgress.value = FileTransferProgress(active = true, count = entries.size)
            try {
                for ((index, entry) in entries.withIndex()) {
                    if (transferCancelled || generation != deviceGeneration) break
                    _transferProgress.value = FileTransferProgress(
                        active = true,
                        label = entry.name,
                        index = index + 1,
                        count = entries.size,
                    )
                    val sourcePath = normalizePath(entry.fullPath)
                    val result = runCatching {
                        var targetName = entry.name
                        var replaced = false
                        if (targetName in existing) {
                            val conflictTarget = joinRemotePath(targetDir, targetName)
                            // 冲突目标与源是同一条目（复制或移动到条目所在目录）：
                            // 目标目录也可能是源目录的符号链接别名，字面路径看不出同一目录
                            val samePath =
                                canonicalStoragePath(conflictTarget) == canonicalStoragePath(sourcePath) ||
                                    (targetName == entry.name && realTarget == realSourceDirectory)
                            // stat 失败（目标已消失或悬空链接）不能挡住冲突处理；按非目录继续
                            val targetIsDirectory = runCatching {
                                isDirectoryStat(FileManagerService.stat(conflictTarget))
                            }.getOrDefault(false)
                            // 同一条目替换时设备端不写入，按目录提示「内容会被删除」与结果不符
                            val replaceDeletesTarget = targetIsDirectory && !samePath
                            val applied = appliedConflictAction
                            val action = when {
                                // 「全部替换」不能跳过目录目标的单独确认：目录内容会被永久删除
                                applied == ConflictAction.REPLACE && replaceDeletesTarget ->
                                    requestConflictDecision(
                                        entry = entry,
                                        replaceDeletesTarget = true,
                                    ).action

                                else -> applied ?: requestConflictDecision(
                                    entry = entry,
                                    replaceDeletesTarget = replaceDeletesTarget,
                                ).action
                            }
                            when (action) {
                                ConflictAction.SKIP -> return@runCatching false
                                ConflictAction.REPLACE -> if (samePath) {
                                    // 目标与源是同一条目，替换后内容与现状一致；
                                    // 备份改名还会让源路径暂时消失，设备端不再写入
                                    replaced = true
                                } else {
                                    // 先把目标改名而不是直接删除：替换失败时还能恢复原目标
                                    val backupName = uniqueName(
                                        existing,
                                        ".$targetName.scrcpy-old",
                                    )
                                    FileManagerService.replaceEntry(
                                        sourcePath = sourcePath,
                                        targetPath = conflictTarget,
                                        backupPath = joinRemotePath(targetDir, backupName),
                                        moving = kind == FileOpKind.MOVE,
                                    ) {
                                        when (kind) {
                                            FileOpKind.MOVE -> FileManagerService.moveEntry(
                                                sourcePath, conflictTarget,
                                            )

                                            FileOpKind.COPY -> FileManagerService.copyEntry(
                                                sourcePath, conflictTarget,
                                            )
                                        }
                                    }
                                    replaced = true
                                }
                                ConflictAction.RENAME -> targetName = uniqueName(existing, entry.name)
                            }
                        }
                        if (!replaced) {
                            val targetPath = joinRemotePath(targetDir, targetName)
                            when (kind) {
                                FileOpKind.MOVE -> FileManagerService.moveEntry(sourcePath, targetPath)
                                FileOpKind.COPY -> FileManagerService.copyEntry(sourcePath, targetPath)
                            }
                        }
                        landedName = targetName
                        if (replaced) replacedCount++
                        if (!replaced && targetName != entry.name) renamedCount++
                        // 复制保留源条目，源名字仍在目标目录里，不能从已知名字里划掉
                        if (kind == FileOpKind.MOVE) existing.remove(entry.name)
                        existing.add(targetName)
                        true
                    }
                    result.fold(
                        onSuccess = { done ->
                            if (done) {
                                succeeded++
                                if (kind == FileOpKind.MOVE) movedSources += sourcePath
                            } else {
                                skipped++
                            }
                        },
                        onFailure = { error ->
                            failed++
                            if (firstError == null) {
                                firstError = error.message ?: error.javaClass.simpleName
                            }
                        },
                    )
                }
            } finally {
                _transferProgress.value = FileTransferProgress()
                _pendingConflict.value = null
                appliedConflictAction = null
            }
            if (generation != deviceGeneration) return@launch
            if (movedSources.isNotEmpty()) {
                _directoryCache.update { cache ->
                    val list = cache[sourceDirectory] ?: return@update cache
                    cache + (sourceDirectory to list.filterNot { normalizePath(it.fullPath) in movedSources })
                }
            }
            // 目标目录的缓存已经过时：用户从别的目录返回它时必须重新列举，否则看不到刚放进去的文件
            if (targetDir != _currentPath.value) {
                _directoryCache.update { it - targetDir }
            }
            refreshListAfterOperation()
            if (entries.size == 1 && succeeded == 1 && skipped == 0 && failed == 0) {
                when {
                    replacedCount > 0 -> AppRuntime.snackbar(
                        R.string.fm_snack_replaced_single,
                        landedName,
                    )

                    renamedCount > 0 -> AppRuntime.snackbar(
                        if (kind == FileOpKind.MOVE) R.string.fm_snack_moved_renamed_single
                        else R.string.fm_snack_copied_renamed_single,
                        landedName,
                    )

                    else -> AppRuntime.snackbar(
                        if (kind == FileOpKind.MOVE) R.string.fm_snack_moved_single
                        else R.string.fm_snack_copied_single,
                        landedName,
                        targetDir,
                    )
                }
            } else {
                val failureReason = firstError
                if (failed > 0 && failureReason != null) {
                    AppRuntime.snackbar(
                        R.string.fm_snack_op_result_reason,
                        succeeded,
                        skipped,
                        failed,
                        failureReason,
                    )
                } else {
                    AppRuntime.snackbar(R.string.fm_snack_op_result, succeeded, skipped, failed)
                }
            }
            if (!transferCancelled) exitSelection()
        }
    }

    private suspend fun requestConflictDecision(
        entry: RemoteFileEntry,
        replaceDeletesTarget: Boolean,
    ): ConflictDecision {
        val pending = PendingConflict(
            name = entry.name,
            replaceDeletesTarget = replaceDeletesTarget,
            deferred = CompletableDeferred(),
        )
        _pendingConflict.value = pending
        val decision = pending.deferred.await()
        if (_pendingConflict.value === pending) _pendingConflict.value = null
        if (decision.applyToAll) appliedConflictAction = decision.action
        return decision
    }
    /**
     * 删除选中的条目。单项且不是文件夹时不弹进度，多项或含文件夹时用进度弹窗报告位置；
     * 设备端直接 rm，没有回收站，删除不可撤回。
     */
    fun deleteSelected() {
        val entries = selectedEntries.value
        if (entries.isEmpty()) return
        val generation = deviceGeneration
        val directory = normalizePath(_currentPath.value)
        transferCancelled = false
        transferJob?.cancel()
        val showProgress = entries.size > 1 || entries.any { it.isDirectory }
        transferJob = viewModelScope.launch {
            var succeeded = 0
            var failed = 0
            var firstError: String? = null
            val deletedPaths = HashSet<String>()
            if (showProgress) {
                _transferProgress.value = FileTransferProgress(
                    active = true,
                    count = entries.size,
                    deleting = true,
                )
            }
            try {
                for ((index, entry) in entries.withIndex()) {
                    if (transferCancelled || generation != deviceGeneration) break
                    if (showProgress) {
                        _transferProgress.value = FileTransferProgress(
                            active = true,
                            label = entry.name,
                            index = index + 1,
                            count = entries.size,
                            deleting = true,
                        )
                    }
                    val path = normalizePath(entry.fullPath)
                    try {
                        FileManagerService.deleteEntry(path)
                        succeeded++
                        deletedPaths += path
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        failed++
                        if (firstError == null) {
                            firstError = error.message ?: error.javaClass.simpleName
                        }
                    }
                }
            } finally {
                _transferProgress.value = FileTransferProgress()
            }
            if (generation != deviceGeneration) return@launch
            // 从缓存的列表里直接摘掉真正删掉的条目：取消或失败时剩下的项还要留在原位，
            // 刷新期间列表不会被清空再重建
            _directoryCache.update { cache ->
                val list = cache[directory] ?: return@update cache
                cache + (directory to list.filterNot { normalizePath(it.fullPath) in deletedPaths })
            }
            refreshListAfterOperation()
            if (entries.size == 1 && failed == 0) {
                AppRuntime.snackbar(R.string.fm_snack_deleted_single, entries.first().name)
            } else {
                val reason = firstError
                if (reason != null) {
                    AppRuntime.snackbar(
                        R.string.fm_snack_op_result_reason,
                        succeeded, 0, failed, reason,
                    )
                } else {
                    AppRuntime.snackbar(R.string.fm_snack_op_result, succeeded, 0, failed)
                }
            }
            if (!transferCancelled) exitSelection()
        }
    }

    fun uploadFile(context: Context, uri: Uri) {
        viewModelScope.launch {
            val path = currentPath.value
            val generation = deviceGeneration
            val ioToken = startIoProgress(exporting = false, label = "")
            val result = try {
                runCatching {
                    context.contentResolver
                        .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    FileManagerService.uploadFile(
                        context = context,
                        uri = uri,
                        remoteDirectory = path,
                        onProgress = ioProgressReporter(exporting = false, token = ioToken),
                        isCancelled = { ioCancelled },
                    )
                }
            } finally {
                finishIoProgress(ioToken)
            }
            withContext(Dispatchers.Main) {
                if (generation != deviceGeneration || ioToken != ioRequest) return@withContext
                result.onSuccess {
                    AppRuntime.snackbar(R.string.fm_snack_uploaded, path)
                    refreshListAfterOperation()
                }.onFailure { error ->
                    if (ioCancelled) {
                        AppRuntime.snackbar(R.string.app_manager_transfer_aborted)
                        return@onFailure
                    }
                    AppRuntime.snackbar(
                        R.string.fm_snack_upload_failed,
                        error.message ?: error.javaClass.simpleName,
                    )
                }
            }
        }
    }

    fun showEntryDetails(entry: RemoteFileEntry) {
        val generation = deviceGeneration
        // 每次打开详情都换一张令牌：迟到的旧请求不能再覆盖当前选择
        val request = ++detailRequest
        clearDetailsInternal()
        _selectedEntry.value = entry
        _showDetailsSheet.value = true
        _detailLoading.value = true
        viewModelScope.launch {
            var openedSession: DirectorySnapshotSession? = null
            val statResult = runCatching { FileManagerService.stat(entry.fullPath) }
            val linkTargetPath = resolveLinkTarget(entry)
            val targetStatResult =
                linkTargetPath?.let { runCatching { FileManagerService.stat(it) } }
            val snapshotResult =
                if (entry.isDirectory && generation == deviceGeneration) runCatching {
                    val session = DirectorySnapshotSession.open()
                    openedSession = session
                    session.load(entry.fullPath)
                }
                else null

            withContext(Dispatchers.Main) {
                if (generation != deviceGeneration || request != detailRequest ||
                    _selectedEntry.value !== entry
                ) {
                    val stale = openedSession
                    if (stale != null) {
                        viewModelScope.launch { runCatching { stale.close() } }
                    }
                    return@withContext
                }
                _detailLoading.value = false
                // 会话只在结果仍属于当前请求时登记，迟到的旧请求不能覆盖新请求的会话
                val loadedSession = openedSession
                if (snapshotResult?.isSuccess == true) {
                    activeSnapshotSession = loadedSession
                } else if (loadedSession != null) {
                    viewModelScope.launch { runCatching { loadedSession.close() } }
                }
                statResult
                    .onSuccess { _selectedStat.value = it }
                    .onFailure { error ->
                        AppRuntime.snackbar(
                            R.string.fm_snack_read_details_failed,
                            error.message ?: error.javaClass.simpleName,
                        )
                        if (_selectedEntry.value === entry) _selectedEntry.value = null
                    }
                targetStatResult
                    ?.onSuccess { _selectedTargetStat.value = it }
                snapshotResult
                    ?.onSuccess { _selectedSnapshot.value = it }
                    ?.onFailure { error ->
                        AppRuntime.snackbar(
                            R.string.fm_snack_scan_failed,
                            error.message ?: error.javaClass.simpleName,
                        )
                    }
            }
        }
    }

    fun dismissDetails() {
        detailRequest++
        _showDetailsSheet.value = false
    }

    fun toggleRawDetails() {
        _showRawDetails.update { !it }
    }

    /**
     * 把 [entryPath] 改名。只换名字、留在同一目录，所以用移动实现；与原名相同直接视为完成。
     * 目标重名时不动手，交给用户改个名字再来。失败原因交给 [onDone] 显示在改名弹窗里：
     * 提示条落在浮层底部，会被弹窗所在的窗口盖住。
     */
    fun renameEntry(
        entryPath: String?,
        currentName: String,
        rawName: String,
        onDone: (failure: String?) -> Unit,
    ) {
        if (entryPath == null) {
            onDone(null)
            return
        }
        val name = rawName.trim()
        if (name.isBlank()) {
            onDone(AppRuntime.stringResource(R.string.fm_snack_name_empty))
            return
        }
        if (name.contains("/")) {
            onDone(AppRuntime.stringResource(R.string.fm_snack_name_invalid))
            return
        }
        if (name == currentName) {
            onDone(null)
            return
        }
        val sourcePath = entryPath
        val parent = normalizePath(sourcePath.substringBeforeLast('/'))
        val targetPath = joinRemotePath(parent, name)
        val generation = deviceGeneration
        viewModelScope.launch {
            val occupied = runCatching { FileManagerService.exists(targetPath) }
                .getOrElse { error ->
                    onDone(
                        AppRuntime.stringResource(
                            R.string.fm_snack_rename_failed,
                            error.message ?: error.javaClass.simpleName,
                        ),
                    )
                    return@launch
                }
            if (occupied) {
                onDone(AppRuntime.stringResource(R.string.fm_snack_rename_exists, name))
                return@launch
            }
            val result = runCatching { FileManagerService.moveEntry(sourcePath, targetPath) }
            withContext(Dispatchers.Main) {
                if (generation != deviceGeneration) {
                    onDone(null)
                    return@withContext
                }
                result.onSuccess {
                    AppRuntime.snackbar(R.string.fm_snack_renamed_single, name)
                    dismissDetails()
                    exitSelection()
                    _directoryCache.update { it - parent }
                    refreshListAfterOperation()
                    onDone(null)
                }.onFailure { error ->
                    onDone(
                        AppRuntime.stringResource(
                            R.string.fm_snack_rename_failed,
                            error.message ?: error.javaClass.simpleName,
                        ),
                    )
                }
            }
        }
    }

    fun clearDetails() {
        detailRequest++
        clearDetailsInternal()
        _showDetailsSheet.value = false
    }

    private fun clearDetailsInternal() {
        _selectedEntry.value = null
        _selectedStat.value = null
        _selectedTargetStat.value = null
        _selectedSnapshot.value = null
        _detailLoading.value = false
        _showRawDetails.value = false
        val session = activeSnapshotSession
        activeSnapshotSession = null
        if (session != null) {
            viewModelScope.launch { runCatching { session.interrupt() } }
        }
    }

    fun requestDownload(entry: RemoteFileEntry) {
        dismissDetails()
        AppRuntime.snackbar(R.string.fm_snack_download_starting)
        val generation = deviceGeneration
        viewModelScope.launch {
            val ioToken = startIoProgress(exporting = true, label = entry.name)
            try {
                if (entry.isDirectory) {
                    // 详情页里的快照可能已过期：下载前重扫，避免漏掉新增条目或因条目消失整次失败
                    val snapshotResult = runCatching {
                        DirectorySnapshotSession.open().let { session ->
                            try {
                                session.load(entry.fullPath)
                            } finally {
                                runCatching { session.close() }
                            }
                        }
                    }
                    val scanError = snapshotResult.exceptionOrNull()
                    if (scanError != null) {
                        if (scanError is kotlinx.coroutines.CancellationException) throw scanError
                        // 取消会先发出中止提示，随后扫描以 IOException 收尾，不再报扫描失败
                        if (ioCancelled || ioToken != ioRequest) return@launch
                        AppRuntime.snackbar(
                            R.string.fm_snack_scan_failed,
                            scanError.message ?: scanError.javaClass.simpleName,
                        )
                        return@launch
                    }
                    val snapshot = snapshotResult.getOrThrow()
                    val directSaved = FileManagerService.downloadDirectoryToPublicDownloads(
                        snapshot = snapshot,
                        onProgress = ioProgressReporter(exporting = true, token = ioToken),
                        isCancelled = { ioCancelled },
                    )
                    // 中止提示已由 cancelIo 发出，这里只收尾，不再重复提示或切到 SAF 回退
                    if (ioCancelled || ioToken != ioRequest) return@launch
                    when {
                        directSaved -> AppRuntime.snackbar(R.string.fm_snack_downloaded)
                        generation == deviceGeneration && ioToken == ioRequest ->
                            _pendingTreeDownload.value = PendingTreeDownload.Directory(snapshot)
                    }
                } else {
                    val savedFile = FileManagerService.downloadFileToPublicDownloads(
                        remotePath = entry.fullPath,
                        fileName = entry.name,
                        totalBytes = entry.sizeBytes ?: 0L,
                        onProgress = ioProgressReporter(exporting = true, token = ioToken),
                        isCancelled = { ioCancelled },
                    )
                    if (ioCancelled || ioToken != ioRequest) return@launch
                    when {
                        savedFile != null -> _exportedFileTarget.value = ExportedFileTarget(
                            fileName = entry.name,
                            messageRes = R.string.fm_snack_downloaded,
                            file = savedFile,
                        )

                        generation == deviceGeneration && ioToken == ioRequest ->
                            _pendingTreeDownload.value =
                                PendingTreeDownload.File(entry.fullPath, entry.name)
                    }
                }
                if (_pendingTreeDownload.value != null)
                    AppRuntime.snackbar(R.string.fm_snack_cannot_save)
            } finally {
                finishIoProgress(ioToken)
            }
        }
    }

    /**
     * 预览：把文件拉到本机缓存，再交给系统「打开方式」里的应用。
     * 大小不超过 [FilePreview.MAX_BYTES] 即可，格式不限；拉取的暂存件由 [FilePreview] 负责清理。
     */
    fun previewEntry(entry: RemoteFileEntry?) {
        if (entry == null) return
        if (entry.isDirectory) {
            AppRuntime.snackbar(R.string.fm_snack_preview_folder)
            return
        }
        val mimeType = FilePreview.mimeTypeFor(entry.name)
        val sizeBytes = (if (entry === _selectedEntry.value) _selectedStat.value?.sizeBytes else null)
            ?: entry.sizeBytes
            ?: 0L
        if (sizeBytes > FilePreview.MAX_BYTES) {
            AppRuntime.snackbar(
                R.string.fm_snack_preview_too_large,
                FileManagerService.formatSize(FilePreview.MAX_BYTES),
            )
            return
        }
        previewJob?.cancel()
        previewCancelled = false
        val request = ++previewRequest
        previewJob = viewModelScope.launch {
            val generation = deviceGeneration
            val context = AppRuntime.context
            val stagedFile = FilePreview.stagingFile(context, entry.name)
            var handedOff = false
            _previewProgress.value = TransferProgress(
                active = true,
                exporting = true,
                label = entry.name,
                totalBytes = sizeBytes,
                phase = TransferPhase.PREPARE,
            )
            try {
                val pulled = runCatching {
                    withContext(Dispatchers.IO) {
                        stagedFile.outputStream().use { output ->
                            NativeAdbService.pull(entry.fullPath, output) { doneBytes ->
                                // 取消后不必等整份文件落完：回调里直接中断拉取
                                if (previewCancelled || request != previewRequest) {
                                    throw java.io.IOException("preview cancelled")
                                }
                                _previewProgress.update {
                                    it.copy(
                                        doneBytes = doneBytes,
                                        totalBytes = if (it.totalBytes > 0L) it.totalBytes else doneBytes,
                                        phase = TransferPhase.TRANSFER,
                                    )
                                }
                            }
                        }
                    }
                }
                if (generation != deviceGeneration || previewCancelled || request != previewRequest) {
                    return@launch
                }
                if (pulled.isFailure) {
                    AppRuntime.snackbar(
                        R.string.fm_snack_preview_failed,
                        pulled.exceptionOrNull()?.message
                            ?: AppRuntime.stringResource(R.string.fm_unknown),
                    )
                    return@launch
                }
                FilePreview.buildIntent(context, stagedFile, mimeType).fold(
                    onSuccess = { launch ->
                        _pendingPreview.value = PreviewLaunch(stagedFile, launch)
                        handedOff = true
                        dismissDetails()
                    },
                    onFailure = { error ->
                        AppRuntime.snackbar(
                            R.string.fm_snack_preview_failed,
                            error.message ?: AppRuntime.stringResource(R.string.fm_unknown),
                        )
                    },
                )
            } finally {
                // 旧任务的 finally 不能清掉新任务已经在显示的进度
                if (request == previewRequest) _previewProgress.value = TransferProgress()
                // 协程被取消时也要删暂存件，最后才交给外部应用的文件除外
                if (!handedOff) stagedFile.delete()
            }
        }
    }

    /** 取消预览的拉取：已落下的部分在协程结束时删掉，不会拉起外部应用。 */
    fun cancelPreview() {
        if (previewCancelled) return
        previewCancelled = true
        previewRequest++
        previewJob?.cancel()
        // 取消后 finally 的令牌检查已不成立，这里直接收起进度弹窗
        _previewProgress.value = TransferProgress()
        AppRuntime.snackbar(R.string.app_manager_transfer_aborted)
    }

    /** 返回写目标的结果；中断与失败都按未写入返回，半成品由服务层删除。 */
    suspend fun startDownloadToTree(
        context: Context,
        treeUri: Uri,
        request: PendingTreeDownload,
    ): TreeSaveResult {
        val label = when (request) {
            is PendingTreeDownload.File -> request.fileName
            is PendingTreeDownload.Directory -> request.snapshot.remoteRootPath.substringAfterLast('/')
            is PendingTreeDownload.Zip -> request.zipName
        }
        val ioToken = startIoProgress(exporting = true, label = label)
        return try {
            when (request) {
                is PendingTreeDownload.File -> FileManagerService.downloadFileToTree(
                    context = context,
                    treeUri = treeUri,
                    remotePath = request.remotePath,
                    fileName = request.fileName,
                    onProgress = ioProgressReporter(exporting = true, token = ioToken),
                    isCancelled = { ioCancelled },
                ).let { created -> TreeSaveResult(saved = created != null, uri = created) }

                is PendingTreeDownload.Directory -> TreeSaveResult(
                    saved = FileManagerService.downloadDirectoryToTree(
                        context = context,
                        treeUri = treeUri,
                        snapshot = request.snapshot,
                        onProgress = ioProgressReporter(exporting = true, token = ioToken),
                        isCancelled = { ioCancelled },
                    ),
                )

                is PendingTreeDownload.Zip -> TreeSaveResult(
                    saved = FileManagerService.exportZipToTree(
                        context = context,
                        treeUri = treeUri,
                        entries = request.entries,
                        zipName = request.zipName,
                        onProgress = ioProgressReporter(exporting = true, token = ioToken),
                        isCancelled = { ioCancelled },
                    ),
                )
            }
        } finally {
            finishIoProgress(ioToken)
        }
    }

    fun consumePendingTreeDownload() {
        _pendingTreeDownload.value = null
    }

    fun consumeExportedFileTarget() {
        _exportedFileTarget.value = null
    }

    fun saveScrollPosition(path: String, index: Int, offset: Int) {
        _directoryScrollCache.update { it + (path to FileManagerScrollPosition(index, offset)) }
    }

    fun setRefreshing(value: Boolean) {
        _isRefreshing.value = value
    }

    fun exportSelected() {
        val entries = selectedEntries.value
        if (entries.isEmpty()) return
        val generation = deviceGeneration
        // 多选导出的是压缩包，成功提示必须报压缩包名而不是其中第一个条目
        val zipName = if (entries.size > 1) buildExportZipName(currentPath.value) else null
        viewModelScope.launch {
            val directSaved = if (entries.size == 1) {
                val entry = entries.first()
                if (entry.isDirectory) {
                    val ioToken = startIoProgress(exporting = true, label = entry.name)
                    try {
                        val snapshotResult = runCatching {
                            DirectorySnapshotSession.open().let { session ->
                                try {
                                    session.load(entry.fullPath)
                                } finally {
                                    session.close()
                                }
                            }
                        }
                        val snapshot = snapshotResult.getOrNull()
                        if (snapshot == null) {
                            val scanError = snapshotResult.exceptionOrNull()
                            if (scanError is kotlinx.coroutines.CancellationException) throw scanError
                            if (ioCancelled || ioToken != ioRequest) return@launch
                            AppRuntime.snackbar(
                                R.string.fm_snack_scan_failed,
                                snapshotResult.exceptionOrNull()?.message
                                        ?: snapshotResult.exceptionOrNull()?.javaClass?.simpleName
                                        ?: "",
                            )
                            return@launch
                        }
                        FileManagerService.downloadDirectoryToPublicDownloads(
                            snapshot = snapshot,
                            onProgress = ioProgressReporter(exporting = true, token = ioToken),
                            isCancelled = { ioCancelled },
                        ).also { saved ->
                            if (!saved && !ioCancelled && generation == deviceGeneration)
                                _pendingTreeDownload.value =
                                    PendingTreeDownload.Directory(snapshot)
                        }
                    } finally {
                        finishIoProgress(ioToken)
                    }
                } else {
                    val ioToken = startIoProgress(exporting = true, label = entry.name)
                    try {
                        val savedFile = FileManagerService.downloadFileToPublicDownloads(
                            remotePath = entry.fullPath,
                            fileName = entry.name,
                            totalBytes = entry.sizeBytes ?: 0L,
                            onProgress = ioProgressReporter(exporting = true, token = ioToken),
                            isCancelled = { ioCancelled },
                        )
                        when {
                            savedFile != null -> {
                                _exportedFileTarget.value = ExportedFileTarget(
                                    fileName = entry.name,
                                    messageRes = R.string.fm_snack_exported_single,
                                    file = savedFile,
                                )
                                true
                            }

                            !ioCancelled && generation == deviceGeneration -> {
                                _pendingTreeDownload.value =
                                    PendingTreeDownload.File(entry.fullPath, entry.name)
                                false
                            }

                            else -> false
                        }
                    } finally {
                        finishIoProgress(ioToken)
                    }
                }
            } else {
                exportZip(entries, generation, requireNotNull(zipName))
            }
            if (generation != deviceGeneration) return@launch
            // 取消提示已在 cancelIo 里发出，这里只停止后续流程
            if (ioCancelled) return@launch
            if (_pendingTreeDownload.value != null) {
                AppRuntime.snackbar(R.string.fm_snack_cannot_save)
            } else if (directSaved) {
                // 单文件成功已交给 ExportedFileTarget，这里只报目录与多选压缩包
                if (entries.size > 1) AppRuntime.snackbar(R.string.fm_snack_export_complete)
                if (entries.size == 1 && entries.first().isDirectory)
                    AppRuntime.snackbar(R.string.fm_snack_exported_single)
                exitSelection()
            }
        }
    }

    /** 取消导入/导出：先复位进度并提示，再中断任务；半成品由服务层删除。 */
    fun cancelIo() {
        ioCancelled = true
        _ioProgress.value = TransferProgress()
        AppRuntime.snackbar(R.string.app_manager_transfer_aborted)
        activeIoJob?.cancel()
    }

    /** 起始进度：阶段置 PREPARE，等第一个字节到达再切成 TRANSFER。返回本次传输的令牌。 */
    private suspend fun startIoProgress(exporting: Boolean, label: String): Int {
        val token = ++ioRequest
        activeIoJob = kotlin.coroutines.coroutineContext[Job]
        ioCancelled = false
        _ioProgress.value = TransferProgress(
            active = true,
            exporting = exporting,
            label = label,
            phase = TransferPhase.PREPARE,
        )
        return token
    }

    private fun ioProgressReporter(
        exporting: Boolean,
        token: Int,
    ): (Long, Long, String) -> Unit = { doneBytes, totalBytes, label ->
        if (token == ioRequest) {
            val current = _ioProgress.value
            _ioProgress.value = current.copy(
                active = true,
                exporting = exporting,
                label = label.ifBlank { current.label },
                doneBytes = doneBytes,
                totalBytes = totalBytes,
                phase = TransferPhase.TRANSFER,
            )
        }
    }

    private fun finishIoProgress(token: Int) {
        if (token != ioRequest) return
        activeIoJob = null
        _ioProgress.value = TransferProgress()
    }

    private suspend fun exportZip(
        entries: List<RemoteFileEntry>,
        generation: Int,
        zipName: String,
    ): Boolean {
        val ioToken = startIoProgress(exporting = true, label = zipName)
        return try {
            FileManagerService.exportZipToPublicDownloads(
                entries = entries,
                zipName = zipName,
                onProgress = ioProgressReporter(exporting = true, token = ioToken),
                isCancelled = { ioCancelled },
            ).also { saved ->
                if (!saved && !ioCancelled && generation == deviceGeneration)
                    _pendingTreeDownload.value = PendingTreeDownload.Zip(entries, zipName)
            }
        } finally {
            finishIoProgress(ioToken)
        }
    }

    fun downloadToTree(context: Context, treeUri: Uri) {
        val request = _pendingTreeDownload.value
        _pendingTreeDownload.value = null
        if (request == null) return
        viewModelScope.launch {
            val result = runCatching {
                context.contentResolver
                    .takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                startDownloadToTree(context, treeUri, request)
            }
            withContext(Dispatchers.Main) {
                val zip = request is PendingTreeDownload.Zip
                result
                    .onSuccess { outcome ->
                        when {
                            outcome.saved && zip -> {
                                AppRuntime.snackbar(R.string.fm_snack_export_complete)
                                exitSelection()
                            }

                            // 单文件交给 ExportedFileTarget 配「安装/打开」；目录与压缩包只报完成
                            outcome.saved && request is PendingTreeDownload.File &&
                                    outcome.uri != null -> _exportedFileTarget.value =
                                ExportedFileTarget(
                                    fileName = request.fileName,
                                    messageRes = R.string.fm_snack_download_complete,
                                    uri = outcome.uri,
                                )

                            outcome.saved ->
                                AppRuntime.snackbar(R.string.fm_snack_download_complete)

                            ioCancelled ->
                                AppRuntime.snackbar(R.string.app_manager_transfer_aborted)

                            else -> AppRuntime.snackbar(
                                if (zip) R.string.fm_snack_export_failed
                                else R.string.fm_snack_download_failed,
                                AppRuntime.stringResource(R.string.fm_unknown),
                            )
                        }
                    }
                    .onFailure { error ->
                        if (ioCancelled) {
                            AppRuntime.snackbar(R.string.app_manager_transfer_aborted)
                            return@onFailure
                        }
                        AppRuntime.snackbar(
                            if (request is PendingTreeDownload.Zip) R.string.fm_snack_export_failed
                            else R.string.fm_snack_download_failed,
                            error.message ?: error.javaClass.simpleName,
                        )
                    }
            }
        }
    }

    fun updateSort(sortBy: FileManagerSortField? = null, descending: Boolean? = null) {
        viewModelScope.launch {
            appSettings.updateBundle {
                it.copy(
                    fileManagerSortBy = (sortBy ?: sortField.value).name,
                    fileManagerSortDescending = descending ?: sortDescending.value,
                )
            }
        }
    }
}

/** 目录与名字拼成完整路径；根目录本身不含结尾斜杠，拼出来是 "/name"。 */
private fun joinRemotePath(directory: String, name: String): String {
    val base = directory.trimEnd('/')
    return "$base/$name"
}

/** 导出包的默认名：当前目录名 + 时间戳；根目录没有名字，用固定前缀。 */
internal fun buildExportZipName(path: String): String {
    val directoryName = path.trimEnd('/').substringAfterLast('/').ifBlank { "Scrcpy_files" }
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
    return "${directoryName}_$stamp.zip"
}

internal fun buildPathStack(path: String): List<String> {
    val normalized = normalizePath(path)
    if (normalized == ROOT_REMOTE_PATH) return listOf(ROOT_REMOTE_PATH)
    val parts = normalized.trim('/').split('/').filter { it.isNotBlank() }
    val stack = mutableListOf(ROOT_REMOTE_PATH)
    var current = ""
    parts.forEach { part ->
        current += "/$part"
        stack += current
    }
    return stack
}

/** 内部存储在路径里的几种写法：命中任一即视为内部存储的根目录。 */
private val InternalStorageRoots = listOf(
    "/storage/emulated/0",
    "/sdcard",
    "/mnt/sdcard",
    "/storage/self/primary",
)

/** 内部存储根在文件系统里真正的父目录。 */
internal const val INTERNAL_STORAGE_PARENT = "/storage/emulated"

/** 返回 [path] 所属内部存储的根写法；不在内部存储下返回 null。 */
internal fun internalStorageRoot(path: String): String? {
    val normalized = normalizePath(path)
    return InternalStorageRoots.firstOrNull { normalized == it || normalized.startsWith("$it/") }
}

/** 把内部存储的几种写法归一到同一个绝对路径，用于比较两处路径是否指向同一目录。 */
internal fun canonicalStoragePath(path: String): String {
    val normalized = normalizePath(path)
    val root = internalStorageRoot(normalized) ?: return normalized
    return normalized.replaceFirst(root, InternalStorageRoots.first())
}

/** 面包屑的路径节点：内部存储的几种写法折叠成一个节点，其余与 [buildPathStack] 相同。 */
internal fun buildBreadcrumbPaths(path: String): List<String> {
    val normalized = normalizePath(path)
    val root = internalStorageRoot(normalized) ?: return buildPathStack(normalized)
    val stack = mutableListOf(root)
    var current = root
    normalized.removePrefix(root).split('/').filter { it.isNotBlank() }.forEach { part ->
        current += "/$part"
        stack += current
    }
    return stack
}

internal fun normalizePath(path: String): String {
    val trimmed = path.trim()
    if (trimmed.isBlank()) return ROOT_REMOTE_PATH
    return "/" + trimmed
        .trim('/')
        .split('/')
        .filter { it.isNotBlank() }
        .joinToString("/")
        .ifBlank { ROOT_REMOTE_PATH.removePrefix("/") }
}

internal fun sortEntries(
    entries: List<RemoteFileEntry>,
    field: FileManagerSortField,
    descending: Boolean,
): List<RemoteFileEntry> {
    val comparator: Comparator<RemoteFileEntry> = when (field) {
        FileManagerSortField.NAME -> compareBy { it.name.lowercase() }
        FileManagerSortField.SIZE -> compareBy<RemoteFileEntry> {
            it.sizeBytes ?: -1L
        }.thenBy { it.name.lowercase() }

        FileManagerSortField.TIME -> compareBy<RemoteFileEntry> { it.modifiedAt }.thenBy { it.name.lowercase() }
        FileManagerSortField.EXTENSION -> compareBy<RemoteFileEntry>(::extensionSortBucket)
            .thenBy(::extensionSortKey).thenBy { it.name.lowercase() }
    }
    return entries.sortedWith(
        compareByDescending<RemoteFileEntry> { it.isDirectory }
            .then(if (descending) comparator.reversed() else comparator),
    )
}

internal fun resolveLinkTarget(entry: RemoteFileEntry): String? {
    val target = entry.symlinkTarget?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return if (target.startsWith("/")) normalizePath(target)
    else normalizePath(entry.fullPath.substringBeforeLast('/', "") + "/" + target)
}

internal fun isDirectoryStat(stat: RemoteFileStat): Boolean =
    stat.permissions
        ?.startsWith("d") == true ||
            stat.typeLabel
                ?.contains("directory", ignoreCase = true) == true

private fun extensionSortBucket(entry: RemoteFileEntry) =
    if (entry.isDirectory || extensionSortKey(entry).isEmpty()) 0 else 1

private fun extensionSortKey(entry: RemoteFileEntry) =
    if (entry.isDirectory) ""
    else entry.name.substringAfterLast('.', "").lowercase()

