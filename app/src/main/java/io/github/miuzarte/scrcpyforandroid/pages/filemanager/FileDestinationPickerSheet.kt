package io.github.miuzarte.scrcpyforandroid.pages.filemanager

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.pages.FileManagerSortField
import io.github.miuzarte.scrcpyforandroid.pages.buildPathStack
import io.github.miuzarte.scrcpyforandroid.pages.buildBreadcrumbPaths
import io.github.miuzarte.scrcpyforandroid.pages.internalStorageRoot
import io.github.miuzarte.scrcpyforandroid.pages.iconForEntry
import io.github.miuzarte.scrcpyforandroid.pages.normalizePath
import io.github.miuzarte.scrcpyforandroid.pages.sortEntries
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.services.FileManagerService
import io.github.miuzarte.scrcpyforandroid.services.FileOpKind
import io.github.miuzarte.scrcpyforandroid.services.RemoteFileEntry
import io.github.miuzarte.scrcpyforandroid.services.RemoteFileKind
import io.github.miuzarte.scrcpyforandroid.ui.confirm
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import java.time.format.DateTimeFormatter
import top.yukonga.miuix.kmp.basic.BreadcrumbBar
import top.yukonga.miuix.kmp.basic.BreadcrumbItem
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.icon.basic.Close
import top.yukonga.miuix.kmp.icon.extended.AddFolder
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Ok
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

private val PickerRowMinHeight = 64.dp
private val PickerArrowWidth = 10.dp
private val PickerArrowHeight = 16.dp
private val PickerFolderTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd")
private val PickerFileTimeFormatter = DateTimeFormatter.ofPattern("MM/dd")

/**
 * 批量移动/复制的目标目录浮层：从设备存储根开始逐级浏览，确认后把选中的条目交给
 * [onConfirm]。被选条目自身（[excludedPaths]）不能作为目标：行内灰显，点按给出提示而不进入；
 * 其子目录仍可进入浏览，确认时由目标校验拒绝。
 *
 * 路径以面包屑呈现，已经看过的目录结果留在缓存里，回退时直接出列表，子目录内含项数随后
 * 单独补上，不阻塞列表出现。
 */
@Composable
internal fun FileDestinationPickerSheet(
    visible: Boolean,
    mode: FileOpKind,
    rootPath: String,
    excludedPaths: Set<String>,
    busy: Boolean,
    sortField: FileManagerSortField,
    sortDescending: Boolean,
    onCreateFolder: (dirPath: String, name: String, onDone: (failure: String?) -> Unit) -> Unit,
    onConfirm: (targetDir: String) -> Unit,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    var browsePath by rememberSaveable { mutableStateOf(rootPath) }
    var reloadToken by remember { mutableStateOf(0) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var creatingFolder by remember { mutableStateOf(false) }
    var newFolderError by remember { mutableStateOf<String?>(null) }

    // 列目录与内含项数的缓存：同一目录回退/再进时不必再跑一轮 shell
    val entriesCache = remember { mutableMapOf<String, List<RemoteFileEntry>>() }
    val childCountCache = remember { mutableMapOf<String, Long>() }

    var entries by remember { mutableStateOf<List<RemoteFileEntry>?>(null) }
    var childCounts by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var loadError by remember { mutableStateOf<String?>(null) }

    // 每次重新打开都从根目录开始，避免沿用上次的位置
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        browsePath = rootPath
        showNewFolderDialog = false
        creatingFolder = false
        newFolderError = null
        entries = null
        childCounts = emptyMap()
        loadError = null
    }

    val current = normalizePath(browsePath)
    val normalizedRoot = normalizePath(rootPath)
    val atRoot = current == normalizedRoot
    val targetBlocked = excludedPaths.any { excluded ->
        val normalizedExcluded = normalizePath(excluded)
        current == normalizedExcluded || current.startsWith(normalizedExcluded + "/")
    }
    val canConfirm = !busy && !targetBlocked && entries != null

    LaunchedEffect(current, reloadToken, visible, sortField, sortDescending) {
        if (!visible) return@LaunchedEffect
        val path = current
        val cached = entriesCache[path]
        if (cached != null) {
            entries = sortEntries(cached, sortField, sortDescending)
            childCounts = cachedCounts(cached, childCountCache)
        } else {
            entries = null
        }
        loadError = null
        runCatching { FileManagerService.listDirectory(path) }.onSuccess { raw ->
            entriesCache[path] = raw
            if (normalizePath(browsePath) != path) return@onSuccess
            val sorted = sortEntries(raw, sortField, sortDescending)
            entries = sorted
            childCounts = cachedCounts(sorted, childCountCache)
            val directories = sorted
                .filter { it.kind == RemoteFileKind.Directory }
                .map { it.fullPath }
            val missing = directories.filter { it !in childCountCache }
            if (missing.isEmpty()) return@onSuccess
            runCatching { FileManagerService.countDirectoryChildren(missing) }.onSuccess { counts ->
                childCountCache.putAll(counts)
                if (normalizePath(browsePath) == path) {
                    childCounts = childCounts + counts
                }
            }
        }.onFailure { error ->
            if (entries == null) loadError = error.message.orEmpty()
        }
    }

    fun goUp() {
        if (atRoot) {
            onDismissRequest()
            return
        }
        val parent = current.substringBeforeLast('/').ifBlank { "/" }
        browsePath = if (parent.length < normalizedRoot.length) normalizedRoot else parent
    }

    fun goTo(target: String) {
        val normalized = normalizePath(target)
        browsePath = if (normalized.length < normalizedRoot.length) normalizedRoot else normalized
    }

    val storageRoot = internalStorageRoot(current)
    val internalStorageLabel = stringResource(R.string.fm_internal_storage)
    val breadcrumbItems = remember(current, storageRoot, internalStorageLabel) {
        buildBreadcrumbPaths(current).map { path ->
            BreadcrumbItem(
                path = path,
                text = if (path == storageRoot) internalStorageLabel
                else path.substringAfterLast('/').ifEmpty { "/" },
            )
        }
    }

    OverlayBottomSheet(
        show = visible,
        title = stringResource(if (mode == FileOpKind.MOVE) R.string.fm_move_to else R.string.fm_copy_to),
        startAction = {
            IconButton(
                onClick = {
                    haptic.contextClick()
                    goUp()
                },
                modifier = Modifier.offset(y = UiSpacing.SheetHeaderIconOpticalOffset),
            ) {
                Icon(
                    imageVector = if (atRoot) MiuixIcons.Basic.Close else MiuixIcons.Back,
                    contentDescription = stringResource(if (atRoot) R.string.cd_close else R.string.cd_back),
                )
            }
        },
        endAction = {
            Row {
                IconButton(
                    onClick = {
                        haptic.contextClick()
                        showNewFolderDialog = true
                    },
                ) {
                    Icon(
                        imageVector = MiuixIcons.AddFolder,
                        contentDescription = stringResource(R.string.fm_cd_new_folder),
                    )
                }
                IconButton(
                    onClick = {
                        haptic.confirm()
                        onConfirm(current)
                    },
                    enabled = canConfirm,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Ok,
                        contentDescription = stringResource(R.string.button_confirm),
                        tint = if (canConfirm) LocalContentColor.current else colorScheme.disabledOnSurface,
                    )
                }
            }
        },
        onDismissRequest = { if (!busy) onDismissRequest() },
        onDismissFinished = onDismissFinished,
    ) {
        // 提示条宿主：本浮层是独立窗口，主界面的提示条会被整块浮层盖住，
        // 浮层内触发的提示（目标非法、已在该目录、新建结果）改在这里渲染
        val sheetSnackHostState = remember { SnackbarHostState() }
        // 退场动画期间内容仍在组合：宿主只在浮层真正打开时注册，关闭后的提示回到主界面
        DisposableEffect(sheetSnackHostState, visible) {
            if (!visible) return@DisposableEffect onDispose {}
            val unregister = AppRuntime.registerSnackbarHostState(sheetSnackHostState)
            onDispose(unregister)
        }
        BackHandler {
            if (busy) return@BackHandler
            goUp()
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f),
        ) {
            BreadcrumbBar(
                items = breadcrumbItems,
                onItemClick = { index ->
                    if (!busy) {
                        haptic.contextClick()
                        goTo(breadcrumbItems[index].path)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                highlightIndex = breadcrumbItems.lastIndex,
                enabled = !busy,
            )
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                when {
                    entries == null && loadError == null -> PickerLoading()
                    loadError != null -> PickerFailure(
                        message = loadError.orEmpty(),
                        onRetry = { reloadToken += 1 },
                    )

                    entries.isNullOrEmpty() -> PickerEmpty()
                    else -> {
                        val items = entries.orEmpty()
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(items, key = { _, entry -> entry.fullPath }) { index, entry ->
                                val blocked = excludedPaths.any { normalizePath(it) == normalizePath(entry.fullPath) }
                                PickerEntryRow(
                                    entry = entry,
                                    summary = pickerEntrySummary(entry, childCounts[entry.fullPath], blocked),
                                    blocked = blocked,
                                    isFirst = index == 0,
                                    isLast = index == items.lastIndex,
                                    onClick = {
                                        when {
                                            blocked -> AppRuntime.snackbar(R.string.fm_snack_target_inside_source)
                                            entry.kind == RemoteFileKind.Directory -> {
                                                haptic.contextClick()
                                                browsePath = entry.fullPath
                                            }

                                            else -> Unit
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                SnackbarHost(
                    state = sheetSnackHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .onGloballyPositioned {
                            AppRuntime.markSnackbarHostStateLaidOut(sheetSnackHostState)
                        },
                )
            }
        }
    }

    if (showNewFolderDialog) {
        NewFolderDialog(
            show = true,
            busy = creatingFolder,
            error = newFolderError,
            onClearError = { newFolderError = null },
            onDismissRequest = {
                if (!creatingFolder) {
                    showNewFolderDialog = false
                    newFolderError = null
                }
            },
            onConfirm = { name ->
                creatingFolder = true
                newFolderError = null
                onCreateFolder(current, name) { failure ->
                    creatingFolder = false
                    if (failure == null) {
                        entriesCache.remove(current)
                        showNewFolderDialog = false
                        reloadToken += 1
                    } else {
                        newFolderError = failure
                    }
                }
            },
        )
    }
}

/** 已缓存的内含项数，只取当前列表里出现的目录。 */
private fun cachedCounts(
    entries: List<RemoteFileEntry>,
    cache: Map<String, Long>,
): Map<String, Long> = entries
    .mapNotNull { entry -> cache[entry.fullPath]?.let { entry.fullPath to it } }
    .toMap()

@Composable
private fun PickerLoading() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(size = 32.dp)
    }
}

@Composable
private fun PickerEmpty() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = stringResource(R.string.fm_empty_dir),
            fontSize = 14.sp,
            color = colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun PickerFailure(message: String, onRetry: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.fm_load_failed, message),
                fontSize = 14.sp,
                color = colorScheme.onSurfaceVariantSummary,
            )
            TextButton(
                text = stringResource(R.string.app_manager_retry),
                onClick = onRetry,
            )
        }
    }
}

/**
 * 目标目录的一行：文件夹可进入并显示子项数，文件只作为内容标识不可选中。
 */
@Composable
private fun PickerEntryRow(
    entry: RemoteFileEntry,
    summary: String,
    blocked: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val interactive = entry.kind == RemoteFileKind.Directory || blocked
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = PickerRowMinHeight)
            .then(
                rowSurface(
                    first = isFirst,
                    last = isLast,
                    color = colorScheme.surfaceContainer,
                ),
            )
            .pressable(
                interactionSource = interactionSource,
                indication = SinkFeedback(),
                enabled = interactive,
            )
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = interactive,
                onClick = onClick,
            )
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = iconForEntry(entry),
            contentDescription = null,
            tint = if (blocked) colorScheme.disabledOnSurface else LocalContentColor.current,
        )
        Spacer(modifier = Modifier.size(UiSpacing.MediumLarge))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry.name,
                fontSize = 15.sp,
                color = if (blocked) colorScheme.disabledOnSurface else LocalContentColor.current,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (summary.isNotEmpty()) {
                Text(
                    text = summary,
                    fontSize = 13.sp,
                    color = if (blocked) colorScheme.disabledOnSurface else colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            modifier = Modifier.width(28.dp).fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            if (entry.kind == RemoteFileKind.Directory) {
                Icon(
                    imageVector = MiuixIcons.Basic.ArrowRight,
                    contentDescription = null,
                    modifier = Modifier.width(PickerArrowWidth).height(PickerArrowHeight),
                    tint = colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

/** 文件夹显示「日期 | N项」，文件显示「日期 | 大小」；缺字段时省略对应片段。 */
private fun pickerEntrySummary(
    entry: RemoteFileEntry,
    childCount: Long?,
    blocked: Boolean,
): String {
    if (blocked) return ""
    val time = when (entry.kind) {
        RemoteFileKind.Directory -> entry.modifiedAt?.format(PickerFolderTimeFormatter)
        else -> entry.modifiedAt?.format(PickerFileTimeFormatter)
    }
    val detail = when (entry.kind) {
        RemoteFileKind.Directory -> childCount?.let { AppRuntime.stringResource(R.string.fm_item_count, it) }
        else -> entry.sizeBytes?.let { FileManagerService.formatSize(it) }
    }
    return listOfNotNull(time, detail).joinToString(" | ")
}

/** 分节列表的背景：首行圆上角、末行圆下角，其余行保持同色使整块连续。 */
@Composable
private fun rowSurface(first: Boolean, last: Boolean, color: Color): Modifier =
    if (first || last) {
        Modifier.squircleSurface(
            color = color,
            topStart = if (first) 16.dp else 0.dp,
            topEnd = if (first) 16.dp else 0.dp,
            bottomEnd = if (last) 16.dp else 0.dp,
            bottomStart = if (last) 16.dp else 0.dp,
        )
    } else {
        Modifier.background(color)
    }
