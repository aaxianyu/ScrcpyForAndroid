package io.github.miuzarte.scrcpyforandroid.pages

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.AppConfirmDialog
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.AppManagerMotion
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.BATCH_ROW_HEIGHT
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.MaskedTopBarAction
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.TransferProgressDialog
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.navigationBarBottomInset
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.rememberAnimationsDisabled
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.scaledBy
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.rememberGlassHighlight
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.FileBatchAction
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.FileConflictDialog
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.FileDestinationPickerSheet
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.FilePreview
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.rememberExportedFileNotice
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.FileSelectionBottomBar
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.RenameEntryDialog
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.FileTransferDialog
import io.github.miuzarte.scrcpyforandroid.scaffolds.LazyColumn
import io.github.miuzarte.scrcpyforandroid.storage.AppSettings
import io.github.miuzarte.scrcpyforandroid.services.*
import io.github.miuzarte.scrcpyforandroid.ui.*
import io.github.miuzarte.scrcpyforandroid.ui.component.PathBreadcrumbBar
import io.github.miuzarte.scrcpyforandroid.ui.component.liquid.lens
import io.github.miuzarte.scrcpyforandroid.ui.component.liquid.vibrancy
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Close
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.More
import top.yukonga.miuix.kmp.icon.extended.SelectAll
import top.yukonga.miuix.kmp.icon.extended.Show
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.popup.OverlayDropdownPopup
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import kotlinx.coroutines.flow.collectLatest
import top.yukonga.miuix.kmp.utils.PressFeedbackType

@Composable
fun FileManagerScreen(
    bottomInnerPadding: Dp,
    onCanNavigateUpChange: (Boolean) -> Unit = {},
    onNavigateUpActionChange: (((() -> Boolean)?) -> Unit)? = null,
    onBatchBarMountedChange: (Boolean) -> Unit = {},
    bottomBarFloating: Boolean = false,
    bottomBarGlassActive: Boolean = false,
    bottomBarGaussianActive: Boolean = false,
    topBarGlassActive: Boolean = false,
    isCurrentPage: Boolean = true,
) {
    val viewModel: FileManagerViewModel = viewModel()
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val blurBackdrop = rememberBlurBackdrop(LocalEnableBlur.current)
    val blurActive = blurBackdrop != null
    val progressiveBlur = blurActive && LocalBlurMode.current == AppSettings.BlurMode.PROGRESSIVE
    // 顶栏图标圆底只在渐进模糊下出现，随列表滚出顶部淡入
    val topBarGlass = progressiveBlur && topBarGlassActive
    val topBarMaskAlpha = remember { Animatable(0f) }
    val density = LocalDensity.current
    val pullToRefreshState = rememberPullToRefreshState()
    val listState = rememberLazyListState()
    val layoutDirection = LocalLayoutDirection.current

    val animationsDisabled = rememberAnimationsDisabled()
    val isDark = colorScheme.background.luminance() < 0.5f

    val breadcrumbState by viewModel.breadcrumbState.collectAsState()
    val currentPath by viewModel.currentPath.collectAsState()
    // 离开目录的每条路径都要记下位置：返回、面包屑跳转与切页都由这里的快照落盘
    fun saveCurrentScroll() {
        viewModel.saveScrollPosition(
            currentPath,
            listState.firstVisibleItemIndex,
            listState.firstVisibleItemScrollOffset,
        )
    }
    val deviceEpoch by viewModel.deviceEpoch.collectAsState()
    val cachedEntries by viewModel.cachedEntries.collectAsState()
    val loading by viewModel.loading.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val errorText by viewModel.errorText.collectAsState()
    val deviceConnected by viewModel.deviceConnected.collectAsState()
    val displayedEntries by viewModel.displayedEntries.collectAsState()
    val sortField by viewModel.sortField.collectAsState()
    val sortDescending by viewModel.sortDescending.collectAsState()
    val directoryScrollCache by viewModel.directoryScrollCache.collectAsState()
    val pendingTreeDownload by viewModel.pendingTreeDownload.collectAsState()
    val canNavigateUp by viewModel.canNavigateUp.collectAsState()
    val detailLoading by viewModel.detailLoading.collectAsState()
    val selectedEntry by viewModel.selectedEntry.collectAsState()
    val selectedStat by viewModel.selectedStat.collectAsState()
    val selectedTargetStat by viewModel.selectedTargetStat.collectAsState()
    val selectedSnapshot by viewModel.selectedSnapshot.collectAsState()
    val showDetailsSheet by viewModel.showDetailsSheet.collectAsState()
    val showRawDetails by viewModel.showRawDetails.collectAsState()
    val selectionMode by viewModel.selectionMode.collectAsState()
    val selectedPaths by viewModel.selectedPaths.collectAsState()
    val selectedEntries by viewModel.selectedEntries.collectAsState()
    // 「更多」菜单只对单选生效，目标条目直接取自当前选择
    val singleSelection = if (selectedEntries.size == 1) selectedEntries.first() else null
    val ioProgress by viewModel.ioProgress.collectAsState()
    val previewProgress by viewModel.previewProgress.collectAsState()
    val destinationPicker by viewModel.destinationPicker.collectAsState()
    val transferProgress by viewModel.transferProgress.collectAsState()
    val pendingConflict by viewModel.pendingConflict.collectAsState()
    val previewLaunch by viewModel.pendingPreview.collectAsState()
    val previewLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { _ ->
        // 结果码不能区分「选了应用」和「关掉浮层」；暂存件由 FilePreview 的前后台生命周期清理
    }
    LaunchedEffect(previewLaunch) {
        val launch = previewLaunch ?: return@LaunchedEffect
        FilePreview.markLaunched(launch.file)
        previewLauncher.launch(launch.intent)
        viewModel.consumePendingPreview()
    }
    val exportedFileTarget by viewModel.exportedFileTarget.collectAsState()
    val notifyExportedFile = rememberExportedFileNotice()
    // 单文件导出落下后要能一键安装或打开：提示条由这里发，动作按钮才拿得到产物
    LaunchedEffect(exportedFileTarget) {
        val exported = exportedFileTarget ?: return@LaunchedEffect
        viewModel.consumeExportedFileTarget()
        notifyExportedFile(exported)
    }

    var showPathDialog by rememberSaveable { mutableStateOf(false) }
    var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }
    var pathInput by rememberSaveable { mutableStateOf("") }
    var newFolderName by rememberSaveable { mutableStateOf("") }
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var renameTargetPath by rememberSaveable { mutableStateOf<String?>(null) }
    var renameTargetName by rememberSaveable { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    var renameSubmitting by remember { mutableStateOf(false) }
    var createFolderError by remember { mutableStateOf<String?>(null) }
    var createFolderSubmitting by remember { mutableStateOf(false) }
    var jumpError by remember { mutableStateOf<String?>(null) }
    var jumpSubmitting by remember { mutableStateOf(false) }

    fun openRename(entry: RemoteFileEntry?) {
        entry ?: return
        renameTargetPath = entry.fullPath
        renameTargetName = entry.name
        renameError = null
        renameSubmitting = false
        showRenameDialog = true
    }

    val uploadLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            viewModel.uploadFile(context, uri)
        }

    val treeLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) viewModel.downloadToTree(context, uri)
            else viewModel.consumePendingTreeDownload()
        }


    LaunchedEffect(currentPath, deviceEpoch) {
        viewModel.reloadCurrentDirectory(force = false)
    }

    // 标题折叠状态跨目录保持：换目录只换列表内容，不重置顶栏，只有用户滚动才改变折叠量
    val scrollBehavior = rememberPageScrollBehavior()
    // 只在进入目录时恢复一次滚动位置：刷新、删除、排序变化都不回到旧位置
    var pendingScrollRestore by remember(currentPath, deviceEpoch) { mutableStateOf<String?>(currentPath) }
    // 恢复到的位置不在顶部时顶栏跟着收起；收起上限由顶栏布局写入，布局前拿不到，先记下目标态
    var pendingBarCollapse by remember(currentPath, deviceEpoch) { mutableStateOf<Boolean?>(null) }
    // 直接落位没有滚动增量，顶栏收不到而停在旧展开量：收起量按列表位置一起落到位
    fun settleBarCollapse() {
        val collapse = pendingBarCollapse ?: return
        val barState = scrollBehavior.state
        if (barState.heightOffsetLimit == -Float.MAX_VALUE) return
        barState.heightOffset = if (collapse) barState.heightOffsetLimit else 0f
        pendingBarCollapse = null
    }
    // 在排版前落位：LaunchedEffect 要等这一帧画完才执行，列表会先按旧位置画一帧再跳
    SideEffect {
        if (pendingScrollRestore != currentPath || loading) return@SideEffect
        pendingScrollRestore = null
        if (displayedEntries.isEmpty()) return@SideEffect
        val scrollPosition = directoryScrollCache[currentPath] ?: return@SideEffect
        val targetIndex = scrollPosition.index.coerceIn(0, displayedEntries.lastIndex)
        listState.requestScrollToItem(targetIndex, scrollPosition.offset)
        pendingBarCollapse = targetIndex != 0
        settleBarCollapse()
    }

    // 顶栏图标圆底随列表离开顶部淡入：满 48dp 滚动时完全显形。按列表自身位置折算，
    // contentOffset 只是滚动增量，跳转与恢复都不产生增量，回滚时会在离顶部还很远就归零
    LaunchedEffect(progressiveBlur, listState) {
        if (!progressiveBlur) {
            topBarMaskAlpha.snapTo(0f)
            return@LaunchedEffect
        }
        snapshotFlow {
            // 首个可见项已整项滚走就按满额算，只有它还在顶部时偏移才是真实离顶部距离
            val scrolled = if (listState.firstVisibleItemIndex > 0) Float.MAX_VALUE
            else listState.firstVisibleItemScrollOffset.toFloat()
            with(density) { (scrolled / 48.dp.toPx()).coerceIn(0f, 1f) }
        }.collectLatest { target ->
            val duration = AppManagerMotion.MASK_FADE_MS.scaledBy(animationsDisabled)
            topBarMaskAlpha.animateTo(target, tween(duration, easing = LinearEasing))
        }
    }

    // 界面重建时列表按存档恢复滚动位置，顶栏状态却是新造的：按列表位置补上收起量，
    // 否则顶栏停在展开态。布局后调用，此时收起上限已写入
    fun syncBarToRestoredScroll() {
        val barState = scrollBehavior.state
        if (barState.heightOffsetLimit == -Float.MAX_VALUE) return
        if (barState.heightOffset != 0f) return
        val restoredScrolled = listState.firstVisibleItemIndex > 0 ||
            listState.firstVisibleItemScrollOffset > 0
        if (!restoredScrolled) return
        barState.heightOffset = barState.heightOffsetLimit
    }

    LaunchedEffect(isRefreshing) {
        if (isRefreshing) viewModel.reloadCurrentDirectory(force = true)
    }

    LaunchedEffect(pendingTreeDownload) {
        if (pendingTreeDownload != null) treeLauncher.launch(null)
    }

    // 选择模式也吃返回键：返回先退出选择，不离开当前目录
    BackHandler(enabled = selectionMode) { viewModel.exitSelection() }

    // 滑页离开文件页时退出选择态，不留跨页的选择状态
    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) viewModel.exitSelection()
    }

    DisposableEffect(canNavigateUp, selectionMode) {
        onCanNavigateUpChange(canNavigateUp || selectionMode)
        // 不依赖 BackHandler 的注册顺序：宿主询问返回动作时同样先退选择
        onNavigateUpActionChange?.invoke {
            if (selectionMode) {
                viewModel.exitSelection()
                true
            } else {
                saveCurrentScroll()
                viewModel.navigateUp()
            }
        }
        onDispose {
            onCanNavigateUpChange(false)
            onNavigateUpActionChange?.invoke(null)
        }
    }

    // 批量栏要播完退场动画才能卸载，动画结束由底栏回调关闭挂载标志
    var batchBarMounted by remember { mutableStateOf(false) }
    var batchBarSelectedCount by remember { mutableStateOf(0) }
    LaunchedEffect(selectionMode) {
        if (selectionMode) batchBarMounted = true
    }
    LaunchedEffect(selectionMode, selectedPaths.size) {
        if (selectionMode) batchBarSelectedCount = selectedPaths.size
    }
    LaunchedEffect(batchBarMounted) { onBatchBarMountedChange(batchBarMounted) }

    DisposableEffect(Unit) {
        onDispose {
            saveCurrentScroll()
            onBatchBarMountedChange(false)
            viewModel.clearDetails()
        }
    }

    // 顶栏浮在列表之上：列表按实测的顶栏高度留出顶部空间，折叠后内容从模糊顶栏下穿过
    var topBarHeightPx by remember { mutableStateOf(0) }
    val topBarHeight = with(LocalDensity.current) { topBarHeightPx.toDp() }
    val storageRoot = internalStorageRoot(currentPath)
    val internalStorageLabel = stringResource(R.string.fm_internal_storage)
    // 顶栏标题：选择模式显示已选数量，其余显示页名；具体位置由面包屑表达
    val titleText = when {
        selectionMode && selectedPaths.isNotEmpty() ->
            stringResource(R.string.app_manager_selected, selectedPaths.size)

        selectionMode -> stringResource(R.string.app_manager_select_prompt)
        else -> stringResource(R.string.main_tab_files)
    }

    // 渐进模糊下图标叠玻璃圆底，其余模糊模式只显示图标；highlight 仅在圆底材质里生效
    val topBarHighlight = rememberGlassHighlight()
    var sortMenuOpen by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }

    Scaffold { pagePadding ->
        val listPadding = PaddingValues(
            top = topBarHeight,
            bottom = pagePadding.calculateBottomPadding(),
            start = pagePadding.calculateLeftPadding(layoutDirection),
            end = pagePadding.calculateRightPadding(layoutDirection),
        )
        Box(modifier = Modifier.fillMaxSize()) {
            // 采样层只登记列表内容。批量栏是它的兄弟而不是子节点：液态玻璃在采样层内部时
            // 会采样到自己所在的层，RenderNode 图成环，RenderThread 递归后栈溢出
            Box(
                modifier =
                    if (blurActive) Modifier.layerBackdrop(blurBackdrop)
                    else Modifier,
            ) {
                // 标准形态下选择模式会隐藏主 Tab 栏，批量底栏要自己留出系统导航条与栏高
                val listBottomPadding = if (selectionMode && !bottomBarFloating) {
                    navigationBarBottomInset() + BATCH_ROW_HEIGHT
                } else {
                    bottomInnerPadding
                }
                FileManagerPage(
                    contentPadding = listPadding,
                    bottomInnerPadding = listBottomPadding,
                    loading = loading && cachedEntries == null,
                    isRefreshing = isRefreshing,
                    errorText = if (cachedEntries == null) errorText else null,
                    deviceDisconnected = !deviceConnected,
                    displayedEntries = displayedEntries,
                    pullToRefreshState = pullToRefreshState,
                    listState = listState,
                    scrollBehavior = scrollBehavior,
                    layoutDirection = layoutDirection,
                    onRefresh = { viewModel.setRefreshing(true) },
                    selectionMode = selectionMode,
                    selectedPaths = selectedPaths,
                    onClickEntry = { entry ->
                        if (selectionMode) {
                            viewModel.toggleSelection(entry)
                        } else {
                            saveCurrentScroll()
                            viewModel.openEntry(entry)
                        }
                    },
                    onLongClickEntry = { entry ->
                        if (!selectionMode) {
                            haptic.longPress()
                            viewModel.enterSelection(entry)
                        }
                    },
                )
            }
            if (batchBarMounted) {
                FileSelectionBottomBar(
                    visible = selectionMode,
                    selectedCount = batchBarSelectedCount,
                    busy = ioProgress.active || transferProgress.active,
                    floatingForm = bottomBarFloating,
                    systemBarInset = pagePadding.calculateBottomPadding(),
                    backdrop = blurBackdrop,
                    glassActive = bottomBarGlassActive,
                    gaussianActive = bottomBarGaussianActive,
                    animationsDisabled = animationsDisabled,
                    morePreviewVisible = singleSelection != null && !singleSelection.isDirectory,
                    swipeEnabled = isCurrentPage,
                    onAction = { action ->
                        when (action) {
                            FileBatchAction.EXPORT -> viewModel.exportSelected()
                            FileBatchAction.MOVE -> viewModel.openDestinationPicker(FileOpKind.MOVE)
                            FileBatchAction.COPY -> viewModel.openDestinationPicker(FileOpKind.COPY)
                            FileBatchAction.DELETE -> showDeleteConfirm = true
                            FileBatchAction.RENAME -> openRename(singleSelection)

                            FileBatchAction.DETAILS -> singleSelection?.let(viewModel::showEntryDetails)
                            FileBatchAction.PREVIEW -> viewModel.previewEntry(singleSelection)
                            FileBatchAction.MORE -> Unit
                        }
                    },
                    onExitFinished = { if (!selectionMode) batchBarMounted = false },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            // 顶栏自身不采样内容，因此不需要参与模糊采样层
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(if (blurActive) Color.Transparent else colorScheme.surface)
                    .onGloballyPositioned {
                        topBarHeightPx = it.size.height
                        // 界面重建后首帧的收起量要等这一趟布局写入上限才能落位
                        settleBarCollapse()
                        syncBarToRestoredScroll()
                    },
            ) {
                // 栏身高度随折叠一起收缩；渐进模糊常驻，不加滚动淡入
                BlurredBar(backdrop = blurBackdrop) {
                    TopAppBar(
                        title = titleText,
                        largeTitle = titleText,
                        color = Color.Transparent,
                        navigationIcon = {
                            if (selectionMode) {
                                MaskedTopBarAction(
                                    icon = MiuixIcons.Basic.Close,
                                    contentDescription = stringResource(R.string.cd_close),
                                    onClick = viewModel::exitSelection,
                                    maskAlpha = { topBarMaskAlpha.value },
                                    glassActive = topBarGlass,
                                    backdrop = blurBackdrop,
                                    highlight = topBarHighlight,
                                )
                            } else {
                                MaskedTopBarAction(
                                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = stringResource(R.string.fm_cd_parent),
                                    onClick = {
                                        saveCurrentScroll()
                                        viewModel.navigateUp()
                                    },
                                    enabled = canNavigateUp,
                                    maskAlpha = { topBarMaskAlpha.value },
                                    glassActive = topBarGlass,
                                    backdrop = blurBackdrop,
                                    highlight = topBarHighlight,
                                )
                            }
                        },
                        bottomContent = {
                            val breadcrumbItems = remember(
                                breadcrumbState.stack,
                                storageRoot,
                                internalStorageLabel,
                            ) {
                                breadcrumbState.stack.map { path ->
                                    BreadcrumbItem(
                                        path = path,
                                        text = if (path == storageRoot) internalStorageLabel
                                        else path.substringAfterLast('/').ifEmpty { "/" },
                                    )
                                }
                            }
                            // 渐进模糊下胶囊自带材质，胶囊底色因此透明、颜色只留给文字；
                            // 高斯与无模糊沿用库默认实色
                            val materialBackdrop = if (progressiveBlur) blurBackdrop else null
                            val capsuleTint = colorScheme.surfaceContainer
                            // 胶囊只有 32dp 高：折射带一旦越过半高，上下两条带就在中线相接，
                            // 背景会被折成镜像并留下一道分界线；限定在 8dp 内保住中央不折射的平面。
                            val capsuleRefraction = 8.dp
                            val capsuleBlurColors = BlurDefaults.blurColors(
                                blendColors = listOf(
                                    BlendColorEntry(
                                        color = capsuleTint.copy(
                                            alpha = AppManagerMotion
                                                .GAUSSIAN_FALLBACK_CONTAINER_ALPHA,
                                        ),
                                    ),
                                ),
                            )
                            val segmentModifier: (Boolean, Boolean) -> Modifier =
                                if (materialBackdrop != null) {
                                    { _, _ ->
                                        Modifier
                                            .dropShadow(
                                                shape = CircleShape,
                                                shadow = Shadow(
                                                    radius = 10.dp,
                                                    color = Color.Black,
                                                    alpha = if (isDark) 0.24f else 0.12f,
                                                ),
                                            )
                                            .then(
                                                if (topBarGlass) {
                                                    Modifier.drawBackdrop(
                                                        backdrop = materialBackdrop,
                                                        shape = { CircleShape },
                                                        effects = {
                                                            padding = maxOf(
                                                                padding,
                                                                AppManagerMotion
                                                                    .GLASS_SAMPLE_PADDING_DP.dp.toPx(),
                                                            )
                                                            vibrancy()
                                                            blur(
                                                                AppManagerMotion.GLASS_BLUR_DP.dp.toPx(),
                                                                AppManagerMotion.GLASS_BLUR_DP.dp.toPx(),
                                                            )
                                                            lens(
                                                                refractionHeight = capsuleRefraction.toPx(),
                                                                refractionAmount = capsuleRefraction.toPx(),
                                                            )
                                                        },
                                                        highlight = {
                                                            topBarHighlight.value.copy(alpha = 0.75f)
                                                        },
                                                        onDrawSurface = {
                                                            drawRect(
                                                                capsuleTint.copy(
                                                                    alpha = AppManagerMotion
                                                                        .GLASS_CONTAINER_ALPHA,
                                                                ),
                                                            )
                                                        },
                                                    )
                                                } else {
                                                    Modifier.textureBlur(
                                                        backdrop = materialBackdrop,
                                                        shape = CircleShape,
                                                        blurRadius = AppManagerMotion
                                                            .GAUSSIAN_FALLBACK_BLUR,
                                                        colors = capsuleBlurColors,
                                                    )
                                                },
                                            )
                                    }
                                } else {
                                    { _, _ -> Modifier }
                                }
                            PathBreadcrumbBar(
                                items = breadcrumbItems,
                                onItemClick = { index ->
                                    if (!selectionMode) {
                                        haptic.contextClick()
                                        saveCurrentScroll()
                                        viewModel.jumpToPath(breadcrumbState.stack[index])
                                    }
                                },
                                highlightIndex = breadcrumbState.highlightIndex,
                                enabled = !selectionMode,
                                colors = if (materialBackdrop != null) {
                                    BreadcrumbBarDefaults.breadcrumbBarColors(
                                        color = colorScheme.onBackground,
                                        backgroundColor = Color.Transparent,
                                        highlightBackgroundColor = Color.Transparent,
                                    )
                                } else {
                                    BreadcrumbBarDefaults.breadcrumbBarColors()
                                },
                                segmentModifier = segmentModifier,
                                pressScale = materialBackdrop != null,
                            )
                        },
                        actions = {
                            if (selectionMode) {
                                val allSelected = displayedEntries.isNotEmpty() &&
                                    displayedEntries.all { it.fullPath in selectedPaths }
                                MaskedTopBarAction(
                                    icon = MiuixIcons.SelectAll,
                                    contentDescription = stringResource(
                                        if (allSelected) R.string.cd_clear_selection
                                        else R.string.cd_select_all,
                                    ),
                                    onClick = viewModel::toggleSelectAll,
                                    enabled = displayedEntries.isNotEmpty(),
                                    maskAlpha = { topBarMaskAlpha.value },
                                    glassActive = topBarGlass,
                                    backdrop = blurBackdrop,
                                    highlight = topBarHighlight,
                                    // 图标始终是「全选」，靠颜色区分全选与否
                                    tint = if (allSelected) colorScheme.primary
                                    else colorScheme.onSurface,
                                )
                            } else {
                                val sortOptions = listOf(
                                    stringResource(R.string.fm_sort_name),
                                    stringResource(R.string.fm_sort_size),
                                    stringResource(R.string.fm_sort_time),
                                    stringResource(R.string.fm_sort_extension),
                                )
                                val sortFieldIdx = when (sortField) {
                                    FileManagerSortField.NAME -> 0
                                    FileManagerSortField.SIZE -> 1
                                    FileManagerSortField.TIME -> 2
                                    FileManagerSortField.EXTENSION -> 3
                                }
                                val dirOptions = listOf(
                                    stringResource(R.string.fm_sort_asc),
                                    stringResource(R.string.fm_sort_desc),
                                )
                                val dirIdx = if (sortDescending) 1 else 0
                                Box {
                                    MaskedTopBarAction(
                                        icon = MiuixIcons.Tune,
                                        contentDescription = stringResource(R.string.fm_cd_sort),
                                        onClick = { sortMenuOpen = true },
                                        maskAlpha = { topBarMaskAlpha.value },
                                        glassActive = topBarGlass,
                                        backdrop = blurBackdrop,
                                        highlight = topBarHighlight,
                                    )
                                    OverlayDropdownPopup(
                                        entries = listOf(
                                            DropdownEntry(
                                                items = sortOptions.mapIndexed { i, option ->
                                                    DropdownItem(
                                                        text = option,
                                                        selected = i == sortFieldIdx,
                                                        onClick = {
                                                            viewModel.updateSort(
                                                                sortBy = when (i) {
                                                                    1 -> FileManagerSortField.SIZE
                                                                    2 -> FileManagerSortField.TIME
                                                                    3 -> FileManagerSortField.EXTENSION
                                                                    else -> FileManagerSortField.NAME
                                                                },
                                                            )
                                                        },
                                                    )
                                                },
                                            ),
                                            DropdownEntry(
                                                items = dirOptions.mapIndexed { i, option ->
                                                    DropdownItem(
                                                        text = option,
                                                        selected = i == dirIdx,
                                                        onClick = {
                                                            viewModel.updateSort(
                                                                descending = i == 1,
                                                            )
                                                        },
                                                    )
                                                },
                                            ),
                                        ),
                                        show = sortMenuOpen,
                                        onDismiss = { sortMenuOpen = false },
                                        onDismissFinished = {},
                                        maxHeight = null,
                                        dropdownColors = DropdownDefaults.dropdownColors(),
                                        renderInRootScaffold = true,
                                    )
                                }

                                Box {
                                    MaskedTopBarAction(
                                        icon = MiuixIcons.More,
                                        contentDescription = stringResource(R.string.cd_more),
                                        onClick = { moreMenuOpen = true },
                                        maskAlpha = { topBarMaskAlpha.value },
                                        glassActive = topBarGlass,
                                        backdrop = blurBackdrop,
                                        highlight = topBarHighlight,
                                    )
                                    OverlayDropdownPopup(
                                        entries = listOf(
                                            DropdownEntry(
                                                items = listOf(
                                                    DropdownItem(
                                                        text = stringResource(R.string.fm_goto_path),
                                                        onClick = {
                                                            pathInput = currentPath
                                                            jumpSubmitting = false
                                                            showPathDialog = true
                                                        },
                                                    ),
                                                    DropdownItem(
                                                        text = stringResource(R.string.fm_menu_create_folder),
                                                        onClick = {
                                                            newFolderName = ""
                                                            createFolderSubmitting = false
                                                            showCreateFolderDialog = true
                                                        },
                                                    ),
                                                    DropdownItem(
                                                        text = stringResource(R.string.fm_menu_upload),
                                                        onClick = {
                                                            uploadLauncher.launch(arrayOf("*/*"))
                                                        },
                                                    ),
                                                ),
                                            ),
                                        ),
                                        show = moreMenuOpen,
                                        onDismiss = { moreMenuOpen = false },
                                        onDismissFinished = {},
                                        maxHeight = null,
                                        dropdownColors = DropdownDefaults.dropdownColors(),
                                        renderInRootScaffold = true,
                                    )
                                }
                            }
                        },
                        scrollBehavior = scrollBehavior,
                    )
                }
            }
        }
    }

    TransferProgressDialog(
        progress = ioProgress,
        exporting = ioProgress.exporting,
        onAbortConfirm = viewModel::cancelIo,
        title = stringResource(
            if (ioProgress.exporting) R.string.fm_exporting else R.string.fm_importing,
        ),
        abortTitle = stringResource(
            if (ioProgress.exporting) R.string.app_manager_transfer_abort_title_export
            else R.string.fm_abort_import_title,
            ioProgress.label,
        ),
        abortSummary = stringResource(R.string.fm_abort_summary),
    )

    TransferProgressDialog(
        progress = previewProgress,
        exporting = true,
        onAbortConfirm = viewModel::cancelPreview,
        title = stringResource(R.string.fm_preview_preparing),
        abortTitle = stringResource(R.string.fm_abort_preview_title, previewProgress.label),
        abortSummary = stringResource(R.string.fm_abort_summary),
    )

    // 退场动画期间目标浮层仍需保持组合，退场动画结束后再卸载
    var lastPicker by remember { mutableStateOf<FileDestinationPickerState?>(null) }
    LaunchedEffect(destinationPicker) {
        destinationPicker?.let { lastPicker = it }
    }
    lastPicker?.let { picker ->
        FileDestinationPickerSheet(
            visible = destinationPicker != null,
            mode = picker.kind,
            rootPath = picker.rootPath,
            excludedPaths = picker.entries.mapTo(HashSet()) { it.fullPath },
            busy = transferProgress.active,
            sortField = sortField,
            sortDescending = sortDescending,
            onCreateFolder = viewModel::createFolderIn,
            onConfirm = { targetDir -> viewModel.startTransfer(picker.kind, targetDir) },
            onDismissRequest = viewModel::dismissDestinationPicker,
            onDismissFinished = { lastPicker = null },
        )
    }

    FileTransferDialog(progress = transferProgress, onCancel = viewModel::cancelTransfer)
    FileConflictDialog(conflict = pendingConflict, onResolve = viewModel::resolveConflict)

    AppConfirmDialog(
        visible = showDeleteConfirm,
        title = stringResource(R.string.fm_delete_title),
        summary = if (selectedPaths.size > 1) {
            stringResource(R.string.fm_delete_summary_multi, selectedPaths.size)
        } else {
            stringResource(R.string.fm_delete_summary_single)
        },
        confirmLabel = stringResource(R.string.fm_delete_title),
        dangerous = true,
        onConfirm = {
            showDeleteConfirm = false
            viewModel.deleteSelected()
        },
        onDismissRequest = { showDeleteConfirm = false },
    )

    val entry = selectedEntry
    if (entry != null || showDetailsSheet) {
        FileDetailsBottomSheet(
            show = showDetailsSheet,
            content = when {
                detailLoading -> stringResource(R.string.fm_loading_details)
                entry != null && selectedStat != null -> buildDetailsText(
                    stat = selectedStat!!,
                    targetStat = selectedTargetStat,
                    directorySnapshot =
                        if (entry.isDirectory) selectedSnapshot
                        else null,
                    showRaw = showRawDetails,
                )

                else -> stringResource(R.string.fm_no_details)
            },
            onDismissRequest = viewModel::dismissDetails,
            onDismissFinished = viewModel::clearDetails,
            onToggleRaw = viewModel::toggleRawDetails,
            showingRaw = showRawDetails,
            onDownload = { entry?.let { viewModel.requestDownload(it) } },
            downloadEnabled = entry != null
                    && !detailLoading
                    && (!entry.isDirectory || selectedSnapshot != null),
            onRename = { openRename(entry) },
            renameEnabled = entry != null && !detailLoading && selectedStat != null,
            onPreview = { viewModel.previewEntry(entry) },
            previewEnabled = entry != null && !detailLoading && !entry.isDirectory,
        )
    }

    // 详情收起时一并关掉改名弹窗，避免它留在已关闭的浮层之上。
    // 首个组合帧里详情尚未展示，不能当成「刚被收起」，只处理真正从展示到收起的变化
    var detailsWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(showDetailsSheet) {
        if (showDetailsSheet) {
            detailsWasOpen = true
        } else if (detailsWasOpen) {
            detailsWasOpen = false
            showRenameDialog = false
            renameSubmitting = false
        }
    }

    RenameEntryDialog(
        show = showRenameDialog,
        initialName = renameTargetName,
        error = renameError,
        onClearError = { renameError = null },
        onDismissRequest = {
            showRenameDialog = false
            renameTargetPath = null
            renameTargetName = ""
            renameError = null
            renameSubmitting = false
        },
        onConfirm = { name ->
            if (!renameSubmitting) {
                renameSubmitting = true
                viewModel.renameEntry(renameTargetPath, renameTargetName, name) { failure ->
                    renameSubmitting = false
                    if (failure == null) {
                        showRenameDialog = false
                        renameTargetPath = null
                        renameTargetName = ""
                    } else {
                        renameError = failure
                    }
                }
            }
        },
        submitting = renameSubmitting,
    )

    PathJumpDialog(
        show = showPathDialog,
        path = pathInput,
        error = jumpError,
        onPathChange = {
            pathInput = it
            jumpError = null
        },
        onDismissRequest = {
            showPathDialog = false
            jumpError = null
            jumpSubmitting = false
        },
        onConfirm = {
            if (!jumpSubmitting) {
                jumpSubmitting = true
                viewModel.submitJumpPath(pathInput) { failure ->
                    jumpSubmitting = false
                    if (failure == null) {
                        showPathDialog = false
                    } else {
                        jumpError = failure
                    }
                }
            }
        },
        submitting = jumpSubmitting,
    )

    CreateFolderDialog(
        show = showCreateFolderDialog,
        folderName = newFolderName,
        error = createFolderError,
        onFolderNameChange = {
            newFolderName = it
            createFolderError = null
        },
        onDismissRequest = {
            showCreateFolderDialog = false
            createFolderError = null
            createFolderSubmitting = false
        },
        onConfirm = {
            if (!createFolderSubmitting) {
                createFolderSubmitting = true
                viewModel.createFolder(newFolderName) { failure ->
                    createFolderSubmitting = false
                    if (failure == null) {
                        showCreateFolderDialog = false
                    } else {
                        createFolderError = failure
                    }
                }
            }
        },
        submitting = createFolderSubmitting,
    )
}

@Composable
private fun FileManagerPage(
    contentPadding: PaddingValues,
    bottomInnerPadding: Dp,
    loading: Boolean,
    isRefreshing: Boolean,
    errorText: String?,
    deviceDisconnected: Boolean,
    displayedEntries: List<RemoteFileEntry>,
    pullToRefreshState: PullToRefreshState,
    listState: LazyListState,
    scrollBehavior: ScrollBehavior? = null,
    layoutDirection: LayoutDirection,
    onRefresh: () -> Unit,
    selectionMode: Boolean,
    selectedPaths: Set<String>,
    onClickEntry: (RemoteFileEntry) -> Unit,
    onLongClickEntry: (RemoteFileEntry) -> Unit,
) {
    val fileCardMinWidth = 220.dp
    val listHorizontalPadding =
        contentPadding.calculateLeftPadding(layoutDirection) +
                contentPadding.calculateRightPadding(layoutDirection) +
                UiSpacing.PageHorizontal * 2

    PullToRefresh(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        pullToRefreshState = pullToRefreshState,
        refreshTexts = listOf(
            stringResource(R.string.fm_pull_refresh),
            stringResource(R.string.fm_release_refresh),
            stringResource(R.string.fm_refreshing),
            stringResource(R.string.fm_refresh_done),
        ),
        contentPadding = PaddingValues(top = contentPadding.calculateTopPadding() + 12.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val availableListWidth = (maxWidth - listHorizontalPadding)
                .coerceAtLeast(fileCardMinWidth)
            val columns = ((availableListWidth.value + UiSpacing.PageItem.value) /
                    (fileCardMinWidth.value + UiSpacing.PageItem.value)).toInt()
                .coerceAtLeast(1)
            val fileRows = remember(displayedEntries, columns) {
                displayedEntries.chunked(columns)
            }

            @Composable
            fun FileStateContent() {
                when {
                    loading -> FileManagerStatusCard(
                        message = stringResource(R.string.text_loading),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // 断开且无缓存时列表区显示断开状态；已连接的空目录走下面的 fm_empty_dir
                    deviceDisconnected && displayedEntries.isEmpty() -> FileManagerStatusCard(
                        message = stringResource(R.string.fm_device_disconnected),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    errorText != null -> FileManagerStatusCard(
                        message = stringResource(R.string.fm_load_failed, errorText),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    displayedEntries.isEmpty() -> FileManagerStatusCard(
                        message = stringResource(R.string.fm_empty_dir),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            LazyColumn(
                contentPadding = contentPadding,
                bottomInnerPadding = bottomInnerPadding,
                state = listState,
                scrollBehavior = scrollBehavior,
                limitLandscapeWidth = false,
            ) {
                // 断开且无缓存时 displayedEntries 为空，已被空列表条件覆盖
                if (loading || errorText != null || displayedEntries.isEmpty()) {
                    item { FileStateContent() }
                } else {
                    items(fileRows) { rowEntries ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(UiSpacing.PageItem),
                        ) {
                            rowEntries.forEach { entry ->
                                FileManagerItemCard(
                                    entry = entry,
                                    summary = FileManagerService.formatSummary(entry),
                                    selectionMode = selectionMode,
                                    selected = entry.fullPath in selectedPaths,
                                    onClick = { onClickEntry(entry) },
                                    onLongClick = { onLongClickEntry(entry) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(72.dp),
                                )
                            }
                            repeat(columns - rowEntries.size) { Box(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileManagerStatusCard(
    message: String,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        Text(
            text = message,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            color = colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun FileManagerItemCard(
    entry: RemoteFileEntry,
    summary: String,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current

    Card(
        modifier = modifier.semantics { if (selectionMode) this.selected = selected },
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = {
            haptic.contextClick()
            onClick()
        },
        onLongPress = onLongClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = iconForEntry(entry),
                contentDescription = null,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = UiSpacing.Medium),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = entry.name,
                        maxLines = 2,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = summary,
                        fontSize = 13.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .width(28.dp)
                        .fillMaxHeight()
                        .padding(end = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Checkbox(
                        state = if (selected) ToggleableState.On else ToggleableState.Off,
                        onClick = null,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FileDetailsBottomSheet(
    show: Boolean,
    content: String,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit,
    onToggleRaw: () -> Unit,
    showingRaw: Boolean,
    onDownload: () -> Unit,
    downloadEnabled: Boolean,
    onRename: () -> Unit,
    renameEnabled: Boolean,
    onPreview: () -> Unit,
    previewEnabled: Boolean,
) {
    val haptic = LocalHapticFeedback.current
    // 浮层窗口首次组合后不再接收内容 lambda 的更新，动态内容必须经 State 在窗口内读取
    val contentState = rememberUpdatedState(content)
    val showingRawState = rememberUpdatedState(showingRaw)
    val renameEnabledState = rememberUpdatedState(renameEnabled)
    val previewEnabledState = rememberUpdatedState(previewEnabled)
    val downloadEnabledState = rememberUpdatedState(downloadEnabled)

    OverlayBottomSheet(
        show = show,
        title = stringResource(R.string.fm_file_details),
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
        startAction = {
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.PageItem)) {
                IconButton(
                    onClick = {
                        haptic.contextClick()
                        onToggleRaw()
                    },
                ) {
                    val raw = showingRawState.value
                    Icon(
                        imageVector =
                            if (!raw) Icons.Rounded.RawOff
                            else Icons.Rounded.RawOn,
                        contentDescription = stringResource(
                            if (!raw) R.string.fm_show_raw
                            else R.string.fm_show_parsed,
                        ),
                    )
                }
                IconButton(
                    onClick = {
                        haptic.contextClick()
                        onRename()
                    },
                    enabled = renameEnabledState.value,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Edit,
                        contentDescription = stringResource(R.string.fm_rename),
                    )
                }
            }
        },
        endAction = {
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.PageItem)) {
                IconButton(
                    onClick = {
                        haptic.contextClick()
                        onPreview()
                    },
                    enabled = previewEnabledState.value,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Show,
                        contentDescription = stringResource(R.string.fm_cd_preview),
                    )
                }
                IconButton(
                    onClick = {
                        haptic.contextClick()
                        onDownload()
                    },
                    enabled = downloadEnabledState.value,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = stringResource(R.string.fm_cd_download),
                    )
                }
            }
        },
    ) {
        // 详情浮层是独立窗口，主界面的提示条会被整块浮层盖住；
        // 浮层内触发的预览失败提示改在这里渲染
        val text = contentState.value
        val sheetSnackHostState = remember { SnackbarHostState() }
        DisposableEffect(sheetSnackHostState, show) {
            if (!show) return@DisposableEffect onDispose {}
            val unregister = AppRuntime.registerSnackbarHostState(sheetSnackHostState)
            onDispose(unregister)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(2f / 3f),
        ) {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                item {
                    TextField(
                        value = text,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.fillMaxWidth(),
                        useLabelAsPlaceholder = true,
                    )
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

@Composable
private fun PathJumpDialog(
    show: Boolean,
    path: String,
    error: String?,
    onPathChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    submitting: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    var textFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(path))
    }
    LaunchedEffect(path) {
        if (textFieldValue.text != path) {
            textFieldValue = TextFieldValue(path, TextRange(path.length))
        }
    }

    OverlayDialog(
        show = show,
        title = stringResource(R.string.fm_goto_path),
        onDismissRequest = { if (!submitting) onDismissRequest() },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical)) {
            TextField(
                value = textFieldValue,
                onValueChange = {
                    textFieldValue = it
                    onPathChange(it.text)
                },
                readOnly = submitting,
                // label = "/storage/emulated/0",
                // useLabelAsPlaceholder = true,
            )
            if (error != null) {
                Text(text = error, fontSize = 13.sp, color = colorScheme.error)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
            ) {
                TextButton(
                    text = stringResource(R.string.button_cancel),
                    onClick = {
                        if (submitting) return@TextButton
                        haptic.contextClick()
                        onDismissRequest()
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(R.string.button_confirm),
                    onClick = {
                        if (submitting) return@TextButton
                        haptic.confirm()
                        onConfirm()
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

@Composable
private fun CreateFolderDialog(
    show: Boolean,
    folderName: String,
    error: String?,
    onFolderNameChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    submitting: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    var textFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(folderName))
    }
    LaunchedEffect(folderName) {
        if (textFieldValue.text != folderName) {
            textFieldValue = TextFieldValue(folderName, TextRange(folderName.length))
        }
    }

    OverlayDialog(
        show = show,
        title = stringResource(R.string.fm_title_create_folder),
        onDismissRequest = { if (!submitting) onDismissRequest() },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical)) {
            TextField(
                value = textFieldValue,
                onValueChange = {
                    textFieldValue = it
                    onFolderNameChange(it.text)
                },
                label = stringResource(R.string.fm_label_new_folder),
                useLabelAsPlaceholder = true,
                readOnly = submitting,
            )
            if (error != null) {
                Text(text = error, fontSize = 13.sp, color = colorScheme.error)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.PageItem),
            ) {
                TextButton(
                    text = stringResource(R.string.button_cancel),
                    onClick = {
                        if (submitting) return@TextButton
                        haptic.contextClick()
                        onDismissRequest()
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(R.string.fm_button_create),
                    onClick = {
                        if (submitting) return@TextButton
                        haptic.confirm()
                        onConfirm()
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

internal fun iconForEntry(entry: RemoteFileEntry): ImageVector = when (entry.kind) {
    RemoteFileKind.Directory -> Icons.Rounded.Folder
    RemoteFileKind.Image -> Icons.Rounded.Image
    RemoteFileKind.Link -> Icons.Rounded.Link
    else -> Icons.AutoMirrored.Rounded.InsertDriveFile
}

private fun buildDetailsText(
    stat: RemoteFileStat,
    targetStat: RemoteFileStat?,
    directorySnapshot: DirectoryDownloadSnapshot?,
    showRaw: Boolean,
): String {
    val details = StringBuilder(
        if (showRaw) stat.rawOutput
        else FileManagerService.formatStatDetails(stat, directorySnapshot),
    )
    if (targetStat != null) {
        details.append("\n\n${AppRuntime.stringResource(R.string.fm_stat_target_info)}\n")
        details.append(
            if (showRaw) targetStat.rawOutput
            else FileManagerService.formatStatDetails(targetStat),
        )
    }
    return details.toString()
}
