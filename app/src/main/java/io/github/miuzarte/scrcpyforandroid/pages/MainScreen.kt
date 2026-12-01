package io.github.miuzarte.scrcpyforandroid.pages

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.BuildConfig
import io.github.miuzarte.scrcpyforandroid.NativeCoreFacade
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.AppManagerMotion
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.blurEffect
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.navigationBarBottomInset
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.rememberAnimationsDisabled
import io.github.miuzarte.scrcpyforandroid.constants.UiMotion
import io.github.miuzarte.scrcpyforandroid.nativecore.NativeAdbService
import io.github.miuzarte.scrcpyforandroid.nativecore.UsbAdbSession
import io.github.miuzarte.scrcpyforandroid.pages.filemanager.FilePreview
import io.github.miuzarte.scrcpyforandroid.scrcpy.Scrcpy
import io.github.miuzarte.scrcpyforandroid.services.*
import io.github.miuzarte.scrcpyforandroid.storage.AppSettings
import io.github.miuzarte.scrcpyforandroid.storage.Settings
import io.github.miuzarte.scrcpyforandroid.storage.Storage.appSettings
import io.github.miuzarte.scrcpyforandroid.storage.Storage.quickDevices
import io.github.miuzarte.scrcpyforandroid.ui.*
import io.github.miuzarte.scrcpyforandroid.ui.consumeBottomBarSwipes
import io.github.miuzarte.scrcpyforandroid.ui.component.FloatingBottomBar
import io.github.miuzarte.scrcpyforandroid.ui.component.FloatingBottomBarItem
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.nav.core.*
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransition
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import java.io.File
import top.yukonga.miuix.kmp.blur.layerBackdrop as miuixLayerBackdrop

private const val TERMINAL_FONT_RELATIVE_PATH = "terminal/font.ttf"

private fun terminalFontFile(context: Context): File {
    return File(context.filesDir, TERMINAL_FONT_RELATIVE_PATH)
}

private fun copyTerminalFontToPrivate(context: Context, uri: Uri) {
    val target = terminalFontFile(context)
    target.parentFile?.mkdirs()
    context.contentResolver.openInputStream(uri).use { input ->
        requireNotNull(input) { context.getString(R.string.main_font_read_error) }
        target.outputStream().use { output ->
            input.copyTo(output)
        }
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String? {
    return context.contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            val columnIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (columnIndex >= 0 && cursor.moveToFirst()) {
                cursor.getString(columnIndex)
            } else {
                null
            }
        }
}

private enum class MainBottomTabDestination(
    @field:StringRes val labelResId: Int,
    val icon: ImageVector,
) {
    Devices(labelResId = R.string.main_tab_devices, icon = Icons.Rounded.Devices),
    Terminal(labelResId = R.string.main_tab_terminal, icon = Icons.Rounded.Terminal),
    Files(labelResId = R.string.main_tab_files, icon = Icons.Rounded.Folder),
    Settings(labelResId = R.string.main_tab_settings, icon = Icons.Rounded.Settings);
}

@Serializable
sealed interface RootScreen: NavKey {
    @Serializable
    data object Home: RootScreen

    @Serializable
    data object Advanced: RootScreen

    @Serializable
    data object About: RootScreen

    @Serializable
    data object ThemeSettings: RootScreen

    @Serializable
    data object VirtualButtonOrder: RootScreen

    @Serializable
    data object SwipeFloatingBallOrder: RootScreen
    @Serializable
    data object FullscreenControl: RootScreen // compatibility mode

    @Serializable
    data object UtilityTools: RootScreen
    @Serializable
    data object AppManager: RootScreen
    @Serializable
    data object AppCompare: RootScreen
    @Serializable
    data class AppDetail(val packageName: String): RootScreen
    @Serializable
    data object DeviceInfo: RootScreen
    @Serializable
    data class ScrcpyOptionRecord(val profileId: String): RootScreen
}

@Composable
fun MainScreen() {
    // Environment
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val appContext = context.applicationContext
    val activity = remember(context) { context as? Activity }

    // Scopes
    val scope = rememberCoroutineScope()
    val taskScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    // Global controllers provided to the compose tree
    val snackHostState = remember { SnackbarHostState() }
    val snackbarController = remember(scope, snackHostState) {
        SnackbarController(
            scope = scope,
            hostState = snackHostState,
        )
    }

    DisposableEffect(snackHostState) {
        val unregister = AppRuntime.registerSnackbarHostState(snackHostState)
        onDispose(unregister)
    }

    // Root navigation and UI chrome state
    val saveableStateHolder = rememberSaveableStateHolder()
    val tabs = remember { MainBottomTabDestination.entries }
    val pagerState = rememberPagerState(
        initialPage = MainBottomTabDestination.Devices.ordinal,
        pageCount = { tabs.size },
    )
    var selectedTabIndex by rememberSaveable {
        mutableIntStateOf(MainBottomTabDestination.Devices.ordinal)
    }
    var pagerNavigationJob by remember { mutableStateOf<Job?>(null) }
    var isPagerNavigating by remember { mutableStateOf(false) }
    // 导航请求序号：只有最新一次请求能给导航状态收尾，被取消的旧任务什么都不做
    var pagerNavigationId by remember { mutableIntStateOf(0) }
    val currentTab = tabs[selectedTabIndex]
    val rootBackStack = rememberNavBackStack<RootScreen>(RootScreen.Home)
    val currentRootScreen = rootBackStack.lastOrNull() as? RootScreen ?: RootScreen.Home
    var showReorderDevices by rememberSaveable { mutableStateOf(false) }
    var lastExitBackPressAtMs by rememberSaveable { mutableLongStateOf(0L) }
    var fileTabCanNavigateUp by remember { mutableStateOf(false) }
    var fileTabNavigateUp by remember { mutableStateOf<(() -> Boolean)?>(null) }
    // 文件页批量栏的挂载状态：退场动画期间保持挂载，底栏在这段时间继续让位
    var fileBarMounted by remember { mutableStateOf(false) }
    // 批量栏只在文件页顶替底栏；滑到别的页时底栏照常出现
    val batchChromeActive = fileBarMounted && selectedTabIndex == MainBottomTabDestination.Files.ordinal
    // 标准形态主 Tab 栏实测高度：选择模式下底栏槽位消失，提示条用这个高度补位，避免底栏回归时被顶起
    var standardTabBarHeightPx by remember { mutableIntStateOf(0) }
    // 悬浮底栏是叠加层，不参与 Scaffold 布局，提示条要按它的实测高度上抬才不会压在栏上
    var floatingTabBarHeightPx by remember { mutableIntStateOf(0) }
    // 预览件在退到后台之后才可能被外部应用读着：回到前台就算预览结束，把它删掉
    val appLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(appLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> FilePreview.onAppStopped()
                Lifecycle.Event.ON_RESUME -> FilePreview.onAppResumed()
                else -> Unit
            }
        }
        appLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { appLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val animationsDisabled = rememberAnimationsDisabled()
    // 批量模式下两根栏都不组合；退出批量模式重新挂载时 alpha 从 0 淡入
    val floatingTabBarAlpha by animateFloatAsState(
        targetValue = if (batchChromeActive) 0f else 1f,
        animationSpec = tween(
            durationMillis = if (animationsDisabled) 0 else AppManagerMotion.GROUP_BAR_EXIT_MS,
            easing = FastOutSlowInEasing,
        ),
        label = "floatingTabBarAlpha",
    )
    val standardTabBarAlpha by animateFloatAsState(
        targetValue = if (batchChromeActive) 0f else 1f,
        animationSpec = tween(
            durationMillis = if (animationsDisabled) 0 else AppManagerMotion.STANDARD_BAR_MS,
            easing = FastOutSlowInEasing,
        ),
        label = "standardTabBarAlpha",
    )
    var terminalGestureLock by remember { mutableStateOf(false) }
    var devicePreviewGestureLock by remember { mutableStateOf(false) }
    // F7「返回设备页」：本次切换临时关掉页面转场动画（0ms 瞬时收敛）
    var instantNavTransition by remember { mutableStateOf(false) }

    // Scroll behaviors
    val devicesPageScrollBehavior = MiuixScrollBehavior(
        canScroll = { currentTab == MainBottomTabDestination.Devices },
    )
    val terminalPageScrollBehavior = MiuixScrollBehavior(
        canScroll = { currentTab == MainBottomTabDestination.Terminal },
    )
    val settingsPageScrollBehavior = MiuixScrollBehavior(
        canScroll = { currentTab == MainBottomTabDestination.Settings },
    )
    // Navigation helpers
    val rootNavigator = remember {
        RootNavigator(
            push = { rootBackStack.add(it) },
            pop = {
                if (rootBackStack.size > 1)
                    rootBackStack.removeAt(rootBackStack.lastIndex)
            },
            isCurrent = { route -> rootBackStack.lastOrNull() == route },
            backToDevicesTab = {
                // F7：清掉导航栈中间层直到只剩根，瞬时切到设备 Tab，路径上无残留页面
                instantNavTransition = true
                while (rootBackStack.size > 1) {
                    rootBackStack.removeAt(rootBackStack.lastIndex)
                }
                pagerNavigationJob?.cancel()
                pagerNavigationJob = null
                isPagerNavigating = false
                selectedTabIndex = MainBottomTabDestination.Devices.ordinal
                scope.launch {
                    // 直接切页，不做平滑滚动
                    pagerState.scrollToPage(MainBottomTabDestination.Devices.ordinal)
                }
                // 两帧后恢复转场，避免「无动画」模式下的中间层停帧卡顿
                scope.launch {
                    withFrameNanos { }
                    withFrameNanos { }
                    instantNavTransition = false
                }
            },
        )
    }

    // Shared settings bundles
    val asBundleShared by appSettings.bundleState.collectAsState()
    val asBundleSharedLatest by rememberUpdatedState(asBundleShared)
    var asBundle by rememberSaveable(asBundleShared) { mutableStateOf(asBundleShared) }
    val asBundleLatest by rememberUpdatedState(asBundle)
    LaunchedEffect(asBundleShared) {
        if (asBundle != asBundleShared) {
            asBundle = asBundleShared
        }
    }
    LaunchedEffect(asBundle) {
        delay(Settings.BUNDLE_SAVE_DELAY)
        if (asBundle != asBundleSharedLatest) {
            appSettings.saveBundle(asBundle)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            taskScope.launch {
                appSettings.saveBundle(asBundleLatest)
            }
        }
    }

    val qdBundleShared by quickDevices.bundleState.collectAsState()
    val qdBundleSharedLatest by rememberUpdatedState(qdBundleShared)
    var qdBundle by rememberSaveable(qdBundleShared) { mutableStateOf(qdBundleShared) }
    val qdBundleLatest by rememberUpdatedState(qdBundle)
    LaunchedEffect(qdBundleShared) {
        if (qdBundle != qdBundleShared) {
            qdBundle = qdBundleShared
        }
    }
    LaunchedEffect(qdBundle) {
        delay(Settings.BUNDLE_SAVE_DELAY)
        if (qdBundle != qdBundleSharedLatest) {
            quickDevices.saveBundle(qdBundle)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            taskScope.launch {
                quickDevices.saveBundle(qdBundleLatest)
            }
        }
    }

    // Scrcpy instance and session state
    // 实例与连接服务由 AppRuntime 持有, 跨 Activity 重建复用;
    // 配置变化只回写 sessionConfig, 重建实例会丢掉正在投屏的会话与连接状态
    val customServerUri = asBundle.customServerUri
        .ifBlank { null }
    val customServerVersion = asBundle.customServerVersion
        .ifBlank { Scrcpy.DEFAULT_SERVER_VERSION }
    val serverRemotePath = asBundle.serverRemotePath
        .ifBlank { AppSettings.SERVER_REMOTE_PATH.defaultValue }
    val lowLatency = asBundle.lowLatency
    val sessionConfig = Scrcpy.SessionConfig(
        customServerUri = customServerUri,
        serverVersion = customServerVersion,
        serverRemotePath = serverRemotePath,
        lowLatency = lowLatency,
    )

    val session = remember(appContext) { AppRuntime.obtainSession(sessionConfig) }
    val scrcpy = session.scrcpy
    val deviceConnectionServices = session.services

    LaunchedEffect(sessionConfig) {
        scrcpy.sessionConfig = sessionConfig
    }

    val deviceTabViewModelFactory = remember(scrcpy, deviceConnectionServices) {
        DeviceTabViewModel.Factory(scrcpy, deviceConnectionServices)
    }

    val deviceTabViewModel: DeviceTabViewModel = viewModel(factory = deviceTabViewModelFactory)

    // Side-effect launchers and composition locals
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        asBundle = asBundle.copy(customServerUri = uri.toString())
    }
    val serverPicker = remember(picker) {
        ServerPicker {
            picker.launch(
                arrayOf(
                    "application/java-archive",
                    "application/octet-stream",
                    "*/*",
                ),
            )
        }
    }
    val terminalFontDocumentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        taskScope.launch {
            val result = runCatching {
                val displayName = queryDisplayName(context, uri)
                    ?.takeIf { it.isNotBlank() }
                    ?: "font.ttf"
                copyTerminalFontToPrivate(context, uri)
                displayName
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { displayName ->
                    asBundle = asBundle.copy(terminalFontDisplayName = displayName)
                    AppRuntime.snackbar(R.string.main_terminal_font_imported)
                }.onFailure { error ->
                    AppRuntime.snackbar(
                        R.string.main_terminal_font_import_failed,
                        error.message ?: error.javaClass.simpleName,
                    )
                }
            }
        }
    }
    val terminalFontPicker = remember(terminalFontDocumentPicker) {
        TerminalFontPicker {
            terminalFontDocumentPicker.launch(
                arrayOf(
                    "font/ttf",
                    "font/otf",
                    "application/x-font-ttf",
                    "application/x-font-otf",
                    "*/*",
                ),
            )
        }
    }

    // Derived flags
    val isFullscreenControlRoute = currentRootScreen is RootScreen.FullscreenControl
    val canNavigateBack = !isFullscreenControlRoute &&
            (rootBackStack.size > 1
                    || selectedTabIndex != MainBottomTabDestination.Devices.ordinal)

    fun navigateToTab(tab: MainBottomTabDestination) {
        val targetIndex = tab.ordinal
        if (targetIndex == selectedTabIndex) {
            return
        }
        pagerNavigationJob?.cancel()
        val navigationId = ++pagerNavigationId
        selectedTabIndex = targetIndex
        isPagerNavigating = true
        pagerNavigationJob = scope.launch {
            try {
                pagerState.animateScrollToPage(
                    page = targetIndex,
                    animationSpec = spring(
                        dampingRatio = UiMotion.PAGE_SWITCH_DAMPING_RATIO,
                        stiffness = UiMotion.PAGE_SWITCH_STIFFNESS,
                    ),
                )
            } finally {
                if (pagerNavigationId == navigationId) {
                    isPagerNavigating = false
                    pagerNavigationJob = null
                    if (pagerState.currentPage != targetIndex) {
                        selectedTabIndex = pagerState.currentPage
                    }
                }
            }
        }
    }

    // 更新检查的 12h 节流在 AppUpdateChecker.ensureChecked 内部（连同上游版本查询）,
    // 这里不再重复判断 lastUpdateCheckAt: 12h 内重开页面直接复用缓存, 省掉一次 GitHub API 调用
    LaunchedEffect(Unit) {
        AppUpdateChecker.ensureChecked(BuildConfig.VERSION_NAME)
    }

    val textMainPressBackAgain = stringResource(R.string.main_press_back_again)
    fun handleBackNavigation() {
        when {
            rootBackStack.size > 1 -> rootNavigator.pop()

            selectedTabIndex == MainBottomTabDestination.Files.ordinal
                    && fileTabCanNavigateUp
                    && fileTabNavigateUp?.invoke() == true
                -> return

            selectedTabIndex != MainBottomTabDestination.Devices.ordinal
                -> navigateToTab(MainBottomTabDestination.Devices)

            else -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastExitBackPressAtMs > 2_000L) {
                    lastExitBackPressAtMs = now
                    Toast.makeText(
                        context,
                        textMainPressBackAgain,
                        Toast.LENGTH_SHORT,
                    ).show()
                    return
                }
                lastExitBackPressAtMs = 0L
                scope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching { deviceTabViewModel.restoreDeviceDisplay() }
                        runCatching { scrcpy.stop() }
                        runCatching { NativeAdbService.disconnect() }
                        // 释放 USB 隧道, 避免进程存活期间 USB 设备被持续占用
                        runCatching { UsbAdbSession.disconnect() }
                        // 清理连接状态 (ConnectionStateStore/AppRuntime)
                        runCatching {
                            deviceConnectionServices.connectionController.disconnectAdbConnection(
                                cause = DisconnectCause.User,
                                statusLine = "Disconnected",
                            )
                            EventLogger.logEvent("App exit: connections released")
                        }
                    }
                    if (asBundle.clearLogsOnExit) {
                        EventLogger.clearLogs()
                    }
                    activity?.finish()
                }
            }
        }
    }

    BackHandler {
        handleBackNavigation()
    }

    PredictiveBackHandler(enabled = canNavigateBack) { progress ->
        try {
            progress.collect { }
            handleBackNavigation()
        } catch (_: CancellationException) {
            // Gesture was cancelled by the system/user.
        }
    }

    DisposableEffect(scrcpy) {
        val listener: (Int, Int) -> Unit = { width, height ->
            scrcpy.updateCurrentSessionSize(width, height)
        }
        NativeCoreFacade.addVideoSizeListener(listener)
        onDispose {
            NativeCoreFacade.removeVideoSizeListener(listener)
        }
    }

    LaunchedEffect(asBundle.adbKeyName) {
        NativeAdbService.keyName =
            asBundle.adbKeyName.ifBlank { AppSettings.ADB_KEY_NAME.defaultValue }
    }

    LaunchedEffect(pagerState.currentPage) {
        if (!isPagerNavigating && selectedTabIndex != pagerState.currentPage) {
            selectedTabIndex = pagerState.currentPage
        }
    }

    val isCrossActivityStyle = asBundle.navTransitionStyle == 1
    val swipeBackDirection = when {
        !asBundle.swipeBack -> NavSwipeDirection.None
        LocalLayoutDirection.current == LayoutDirection.Rtl -> NavSwipeDirection.RightToLeft
        else -> NavSwipeDirection.LeftToRight
    }
    val navTransition: NavTransition =
        if (instantNavTransition) {
            NavTransitions.None
        } else if (isCrossActivityStyle) {
            CrossActivityTransition
        } else {
            NavTransitions.MiuixDefault
        }
    val navCornerRadius = rememberNavSystemCornerRadius()
    val navBackdropColor = colorScheme.surface
    val navEffects = remember(
        isCrossActivityStyle,
        asBundle.swipeBack,
        navCornerRadius,
        navBackdropColor,
    ) {
        NavDisplayEffects(
            enableCornerClip = true,
            cornerClipRadius = navCornerRadius,
            cornerClipMode =
                if (isCrossActivityStyle) NavCornerClipMode.All
                else NavCornerClipMode.Leading,
            dimAmount = 0.5f,
            blockInputDuringTransition = true,
            backdropColor = navBackdropColor,
        )
    }

    val navRootContent: NavEntryBuilder.() -> Unit = {
        entry<RootScreen.Home>(swipeDismiss = swipeBackDirection) {
            val blurBackdrop = rememberBlurBackdrop(enableBlur = asBundle.blur != AppSettings.BlurMode.NONE)
            // 悬浮底栏是否需要采样背后的内容 (液态玻璃和高斯模糊都要)
            val floatingBarBlurActive = asBundle.blur != AppSettings.BlurMode.NONE
            // 液态玻璃
            val floatingBarGlassActive = floatingBarBlurActive && asBundle.floatingBottomBarBlur
            // 液态玻璃关闭时悬浮底栏回退到高斯模糊
            val floatingBarGaussianBlur = floatingBarBlurActive && !asBundle.floatingBottomBarBlur
            val surfaceColor = colorScheme.surface
            val glassBackdrop = rememberLayerBackdrop {
                drawRect(surfaceColor)
                drawContent()
            }

            Scaffold(
                bottomBar = {
                    if (!asBundle.floatingBottomBar && !batchChromeActive) {
                        // 底栏不跟随渐进模糊, 渐进模糊回退到高斯模糊, 没启用模糊则无模糊
                        BlurredBar(backdrop = blurBackdrop, allowProgressive = false) {
                            NavigationBar(
                                modifier = Modifier
                                    .consumeBottomBarSwipes()
                                    .onSizeChanged { standardTabBarHeightPx = it.height }
                                    .graphicsLayer { alpha = standardTabBarAlpha },
                                color =
                                    if (blurBackdrop != null) Color.Transparent
                                    else colorScheme.surface,
                            ) {
                                tabs.forEach { tab ->
                                    NavigationBarItem(
                                        selected = currentTab == tab,
                                        enabled = !batchChromeActive,
                                        onClick = {
                                            haptic.contextClick()
                                            navigateToTab(tab)
                                        },
                                        icon = tab.icon,
                                        label = stringResource(tab.labelResId),
                                    )
                                }
                            }
                        }
                    }
                },
                snackbarHost = {
                    val snackbarBottomPadding = with(LocalDensity.current) {
                        when {
                            asBundle.floatingBottomBar &&
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                floatingTabBarHeightPx > 0 ->
                                12.dp + floatingTabBarHeightPx.toDp()

                            // batchChromeActive 时标准栏不组合、Scaffold 底槽为空，按标准栏高补位；
                            // 栏高含导航条且 Scaffold 已抬过同一段 inset，扣掉避免重复上移
                            !asBundle.floatingBottomBar && batchChromeActive ->
                                (standardTabBarHeightPx.toDp() - navigationBarBottomInset())
                                    .coerceAtLeast(0.dp)

                            else -> 0.dp
                        }
                    }
                    Box(modifier = Modifier.padding(bottom = snackbarBottomPadding)) {
                        SnackbarHost(
                            snackHostState,
                            modifier = Modifier.onGloballyPositioned {
                                AppRuntime.markSnackbarHostStateLaidOut(snackHostState)
                            },
                        )
                    }
                },
            ) { contentPadding ->
                val bottomInnerPadding =
                    if (asBundle.floatingBottomBar)
                        12.dp + 64.dp + contentPadding.calculateBottomPadding()
                    else
                        contentPadding.calculateBottomPadding()

                Box(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (blurBackdrop != null) Modifier.miuixLayerBackdrop(blurBackdrop) else Modifier),
                    ) {
                        val pagerGestureLocked =
                            selectedTabIndex == MainBottomTabDestination.Terminal.ordinal
                                    && terminalGestureLock
                                    || selectedTabIndex == MainBottomTabDestination.Devices.ordinal
                                    && devicePreviewGestureLock

                        HorizontalPager(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (asBundle.floatingBottomBar && floatingBarBlurActive) {
                                        Modifier.miuixLayerBackdrop(glassBackdrop)
                                    } else {
                                        Modifier
                                    },
                                ),
                            state = pagerState,
                            beyondViewportPageCount = 1,
                            userScrollEnabled = !pagerGestureLocked,
                        ) { page ->
                            val tab = tabs[page]
                            saveableStateHolder.SaveableStateProvider(tab.name) {
                                when (tab) {
                                    MainBottomTabDestination.Devices -> DeviceTabScreen(
                                        viewModel = deviceTabViewModel,
                                        scrollBehavior = devicesPageScrollBehavior,
                                        bottomInnerPadding = bottomInnerPadding,
                                        onOpenReorderDevices = { showReorderDevices = true },
                                        onPreviewGestureLockChanged = { locked ->
                                            devicePreviewGestureLock = locked
                                        },
                                        onOpenFullscreenCompat = {
                                            rootNavigator.push(RootScreen.FullscreenControl)
                                        },
                                    )

                                    MainBottomTabDestination.Terminal -> TerminalScreen(
                                        bottomInnerPadding = bottomInnerPadding,
                                        isActive = selectedTabIndex == MainBottomTabDestination.Terminal.ordinal,
                                        onTerminalGestureLockChanged = { locked ->
                                            terminalGestureLock = locked
                                        },
                                    )

                                    MainBottomTabDestination.Files -> FileManagerScreen(
                                        bottomInnerPadding = bottomInnerPadding,
                                        onCanNavigateUpChange = { fileTabCanNavigateUp = it },
                                        onNavigateUpActionChange = { fileTabNavigateUp = it },
                                        onBatchBarMountedChange = { fileBarMounted = it },
                                        bottomBarFloating = asBundle.floatingBottomBar,
                                        bottomBarGlassActive = floatingBarGlassActive,
                                        bottomBarGaussianActive = floatingBarGaussianBlur,
                            topBarGlassActive = floatingBarGlassActive,
                                        isCurrentPage = selectedTabIndex ==
                                            MainBottomTabDestination.Files.ordinal,
                                    )

                                    MainBottomTabDestination.Settings -> SettingsScreen(
                                        scrollBehavior = settingsPageScrollBehavior,
                                        bottomInnerPadding = bottomInnerPadding,
                                        onOpenReorderDevices = { showReorderDevices = true },
                                    )
                                }
                            }
                        }
                    }

                    // 悬浮底栏依赖 InteractiveHighlight, 其内部构造 android.graphics.RuntimeShader (API 33+),
                    // 低版本组合即崩, 故在此拦截, 不依赖设置页的清理
                    if (
                        asBundle.floatingBottomBar &&
                        !batchChromeActive &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ) {
                        FloatingBottomBar(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .graphicsLayer {
                                    alpha = floatingTabBarAlpha
                                    val collapse = 1f - floatingTabBarAlpha
                                    scaleX = 1f - (1f - AppManagerMotion.GROUP_BAR_EXIT_SCALE) * collapse
                                    scaleY = scaleX
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        renderEffect = blurEffect(
                                            maxBlurDp = AppManagerMotion.GROUP_BAR_EXIT_BLUR_DP,
                                            progress = collapse,
                                        )
                                    }
                                }
                                .padding(bottom = 12.dp + contentPadding.calculateBottomPadding())
                                .onSizeChanged { floatingTabBarHeightPx = it.height }
                                .consumeBottomBarSwipes()
                                .clickable(
                                    enabled = !batchChromeActive,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                ),
                            selectedIndex = selectedTabIndex,
                            onSelected = { index ->
                                navigateToTab(tabs[index])
                            },
                            backdrop = glassBackdrop,
                            tabsCount = tabs.size,
                            isBlurEnabled = floatingBarGlassActive,
                            isGaussianBlurEnabled = floatingBarGaussianBlur,
                        ) {
                            tabs.forEach { tab ->
                                FloatingBottomBarItem(
                                    onClick = { navigateToTab(tab) },
                                    modifier = Modifier.defaultMinSize(minWidth = 76.dp),
                                    selected = currentTab == tab,
                                    enabled = !batchChromeActive,
                                ) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = null,
                                        tint = colorScheme.onSurface,
                                    )
                                    Text(
                                        text = stringResource(tab.labelResId),
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp,
                                        color = colorScheme.onSurface,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Visible,
                                    )
                                }
                            }
                        }
                    }

                    ReorderDevicesScreen(
                        show = showReorderDevices,
                        onDismissRequest = { showReorderDevices = false },
                    )
                }
            }
        }

        entry<RootScreen.Advanced>(swipeDismiss = swipeBackDirection) {
            ScrcpyAllOptionsScreen(
                scrollBehavior = rememberPageScrollBehavior(),
                scrcpy = scrcpy,
            )
        }

        entry<RootScreen.About>(swipeDismiss = swipeBackDirection) {
            AboutScreen()
        }

        entry<RootScreen.ThemeSettings>(swipeDismiss = swipeBackDirection) {
            ThemeSettingsScreen()
        }

        entry<RootScreen.VirtualButtonOrder>(swipeDismiss = swipeBackDirection) {
            VirtualButtonOrderScreen(
                scrollBehavior = rememberPageScrollBehavior(),
            )
        }

        entry<RootScreen.SwipeFloatingBallOrder>(swipeDismiss = swipeBackDirection) {
            SwipeFloatingBallOrderScreen(
                scrollBehavior = rememberPageScrollBehavior(),
            )
        }

        entry<RootScreen.FullscreenControl>(swipeDismiss = swipeBackDirection) {
            FullscreenControlRoute(
                scrcpy = scrcpy,
                onBack = rootNavigator.pop,
                isInPip = false,
                autoExitOnStop = true,
            )
        }

        entry<RootScreen.ScrcpyOptionRecord>(swipeDismiss = swipeBackDirection) { route ->
            RecordPreferencesScreen(
                scrollBehavior = rememberPageScrollBehavior(),
                profileId = route.profileId,
                scrcpy = scrcpy,
            )
        }

        entry<RootScreen.UtilityTools>(swipeDismiss = swipeBackDirection) {
            UtilityToolsScreen(
                scrollBehavior = rememberPageScrollBehavior(),
                switchAdbPort = deviceTabViewModel::switchAdbPort,
            )
        }

        entry<RootScreen.AppManager>(swipeDismiss = swipeBackDirection) {
            AppManagerScreen(
                onBackToDevices = rootNavigator.backToDevicesTab,
            )
        }

        entry<RootScreen.AppCompare>(swipeDismiss = swipeBackDirection) {
            AppCompareScreen()
        }

        entry<RootScreen.AppDetail>(swipeDismiss = swipeBackDirection) { route ->
            AppDetailScreen(packageName = route.packageName)
        }

        entry<RootScreen.DeviceInfo>(swipeDismiss = swipeBackDirection) {
            DeviceInfoScreen()
        }
    }

    val themeController = remember(
        asBundle.themeBaseIndex,
        asBundle.monet,
        asBundle.monetSeedIndex,
        asBundle.monetPaletteStyle,
        asBundle.monetColorSpec,
    ) {
        asBundle.createThemeController()
    }

    MiuixTheme(
        controller = themeController,
    ) {
        ApplySystemBarsAppearance(activity?.window)
        CompositionLocalProvider(
            LocalEnableBlur provides (asBundle.blur != AppSettings.BlurMode.NONE),
            LocalBlurMode provides asBundle.blur,
            LocalSquircleEnabled provides asBundle.squircle,
            LocalRootNavigator provides rootNavigator,
            LocalSnackbarController provides snackbarController,
            LocalServerPicker provides serverPicker,
            LocalTerminalFontPicker provides terminalFontPicker,
        ) {
            NavDisplay(
                backStack = rootBackStack,
                onBack = rootNavigator.pop,
                transition = navTransition,
                effects = navEffects,
                content = navRootContent,
            )
        }
    }
}

class ServerPicker(
    val pick: () -> Unit,
)

class TerminalFontPicker(
    val pick: () -> Unit,
)

val LocalServerPicker = staticCompositionLocalOf<ServerPicker> {
    error("No ServerPicker provided")
}

val LocalTerminalFontPicker = staticCompositionLocalOf<TerminalFontPicker> {
    error("No TerminalFontPicker provided")
}
