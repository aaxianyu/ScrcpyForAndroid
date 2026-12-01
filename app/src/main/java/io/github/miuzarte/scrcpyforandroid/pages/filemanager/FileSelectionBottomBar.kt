package io.github.miuzarte.scrcpyforandroid.pages.filemanager

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.AppManagerMotion
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.BATCH_BAR_WIDTH
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.BATCH_ROW_HEIGHT
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.BarActionItem
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.BatchPressFloating
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.BatchPressStandard
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.batchActionColors
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.blurEffect
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.rememberGlassHighlight
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.rememberGlassPressState
import io.github.miuzarte.scrcpyforandroid.ui.BlurredBar
import io.github.miuzarte.scrcpyforandroid.ui.component.FloatingGlassBar
import io.github.miuzarte.scrcpyforandroid.ui.consumeBottomBarSwipes
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.basic.DropdownDefaults
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.MoreCircle
import top.yukonga.miuix.kmp.icon.extended.MoveFile
import top.yukonga.miuix.kmp.icon.extended.Show
import top.yukonga.miuix.kmp.popup.OverlayDropdownPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

/**
 * 选择模式底栏可触发的动作。前三个固定占位，第四个槽位在多选时是 [COPY]、单选时是 [MORE]；
 * 其余动作只出现在「更多」菜单里。
 */
internal enum class FileBatchAction {
    EXPORT,
    MOVE,
    DELETE,
    COPY,
    MORE,
    RENAME,
    DETAILS,
    PREVIEW,
}

/** 批量操作底栏固定展示的前三个槽位。 */
private val BatchBarActions = listOf(
    FileBatchAction.EXPORT,
    FileBatchAction.MOVE,
    FileBatchAction.DELETE,
)

/** 悬浮形态下底栏底边到系统导航条的距离。 */
private val FloatingBarBottomSpace = 12.dp

/**
 * 选择模式的批量操作底栏。
 *
 * 悬浮形态是一条浮在内容上的窄胶囊，底边距系统导航条 12dp；整栏带液态玻璃按压透镜，
 * 单个动作按下时自己的底色层按圆形收缩淡入。标准形态是通宽栏，栏顶一条分割线与正文分界，
 * 栏体自己铺满系统导航条区域，按压层为满宽的方形。
 *
 * 栏内的「更多」在栏的右端向上展开菜单，菜单项由 [selectedCount] 与 [morePreviewVisible] 决定：
 * 仅选中一项时才有「重命名」「文件详情」，且该条目不是目录时才有「预览」。
 *
 * [swipeEnabled] 为 false 时栏体不吞横向滑动，宿主可以据此把滑动换页让出去。
 * [visible] 为 false 时播放退场动画，动画结束后通过 [onExitFinished] 通知调用方卸载。
 * 调用方须在退场期间保持组合，提前卸载会把退场截断成闪现。
 */
@Composable
internal fun FileSelectionBottomBar(
    visible: Boolean,
    selectedCount: Int,
    busy: Boolean,
    floatingForm: Boolean,
    systemBarInset: Dp,
    backdrop: LayerBackdrop?,
    glassActive: Boolean,
    gaussianActive: Boolean,
    animationsDisabled: Boolean,
    morePreviewVisible: Boolean,
    swipeEnabled: Boolean,
    onAction: (FileBatchAction) -> Unit,
    onExitFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = !busy && selectedCount > 0
    val transition = remember(animationsDisabled, floatingForm) {
        BarTransition(animationsDisabled = animationsDisabled, floatingForm = floatingForm)
    }
    val finishExit = rememberUpdatedState(onExitFinished)
    LaunchedEffect(visible) {
        if (visible) {
            transition.enter()
        } else {
            transition.exit()
            finishExit.value()
        }
    }
    val fourthAction = if (selectedCount > 1) FileBatchAction.COPY else FileBatchAction.MORE
    val actions = BatchBarActions + fourthAction
    var moreOpen by remember { mutableStateOf(false) }
    // 数量变化会换掉第四个槽位，菜单此时失去意义，直接收起
    LaunchedEffect(fourthAction) {
        if (fourthAction != FileBatchAction.MORE) moreOpen = false
    }
    val moreMenu: @Composable () -> Unit = {
        FileMoreMenu(
            show = moreOpen,
            enabled = enabled,
            previewVisible = morePreviewVisible,
            onDismiss = { moreOpen = false },
            onPick = { action ->
                moreOpen = false
                onAction(action)
            },
        )
    }
    val swipeModifier = if (swipeEnabled) Modifier.consumeBottomBarSwipes() else Modifier
    if (floatingForm) {
        val highlight = rememberGlassHighlight()
        val press = rememberGlassPressState(enabled = glassActive)
        Box(
            modifier = modifier
                .fillMaxWidth()
                .graphicsLayer {
                    val collapse = 1f - transition.progress.value
                    alpha = transition.progress.value
                    translationY = AppManagerMotion.BATCH_BAR_SLIDE_DP.dp.toPx() * collapse
                    val scale = 1f - FloatingBarEnterScale * collapse
                    scaleX = scale
                    scaleY = scale
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        renderEffect = blurEffect(
                            maxBlurDp = AppManagerMotion.GROUP_BAR_EXIT_BLUR_DP,
                            progress = transition.blur.value,
                        )
                    }
                }
                .then(swipeModifier)
                .padding(bottom = FloatingBarBottomSpace + systemBarInset),
            contentAlignment = Alignment.Center,
        ) {
            // 弹层按父布局边界定位：与胶囊同处一个包裹盒才能锚在它右端、向上展开
            Box {
                FloatingGlassBar(
                    backdrop = backdrop,
                    isBlurEnabled = glassActive,
                    isGaussianBlurEnabled = gaussianActive,
                    pressScaleAmount = AppManagerMotion.PRESS_SCALE_BOTTOM_BAR_DP.dp,
                    pressProgress = { press?.pressProgress?.value ?: 0f },
                    pressModifier = press?.modifier ?: Modifier,
                    highlight = highlight,
                    modifier = Modifier
                        .width(BATCH_BAR_WIDTH)
                        .height(64.dp)
                        .then(press?.gestureModifier ?: Modifier),
                    pressLens = true,
                    pressInnerShadow = true,
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val actionColors = batchActionColors()
                        actions.forEach { action ->
                            BarActionItem(
                                icon = rememberVectorPainter(actionIcon(action)),
                                label = stringResource(actionLabel(action)),
                                enabled = enabled,
                                colors = actionColors,
                                press = BatchPressFloating,
                                onClick = {
                                    if (action == FileBatchAction.MORE) moreOpen = true
                                    else onAction(action)
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                moreMenu()
            }
        }
    } else {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = transition.progress.value
                    translationY = size.height * (1f - transition.progress.value)
                }
                .then(swipeModifier)
                .then(if (backdrop != null) Modifier else Modifier.background(colorScheme.surface)),
        ) {
            BlurredBar(backdrop = backdrop, allowProgressive = false) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().height(BATCH_ROW_HEIGHT),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val actionColors = batchActionColors()
                        actions.forEach { action ->
                            BarActionItem(
                                icon = rememberVectorPainter(actionIcon(action)),
                                label = stringResource(actionLabel(action)),
                                enabled = enabled,
                                colors = actionColors,
                                press = BatchPressStandard,
                                onClick = {
                                    if (action == FileBatchAction.MORE) moreOpen = true
                                    else onAction(action)
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.fillMaxWidth().height(systemBarInset))
                }
            }
            moreMenu()
        }
    }
}

/**
 * 底栏的「更多」菜单：位置提供者按父布局边界对齐右端，于是弹层贴着栏右端、在栏上方展开。
 */
@Composable
private fun FileMoreMenu(
    show: Boolean,
    enabled: Boolean,
    previewVisible: Boolean,
    onDismiss: () -> Unit,
    onPick: (FileBatchAction) -> Unit,
) {
    val items = buildList {
        add(moreMenuItem(R.string.fm_action_copy, MiuixIcons.Copy, enabled) { onPick(FileBatchAction.COPY) })
        add(moreMenuItem(R.string.fm_rename, MiuixIcons.Edit, enabled) { onPick(FileBatchAction.RENAME) })
        add(moreMenuItem(R.string.fm_file_details, MiuixIcons.Info, enabled) { onPick(FileBatchAction.DETAILS) })
        if (previewVisible) {
            add(moreMenuItem(R.string.fm_cd_preview, MiuixIcons.Show, enabled) { onPick(FileBatchAction.PREVIEW) })
        }
    }
    OverlayDropdownPopup(
        entries = listOf(DropdownEntry(items)),
        show = show,
        onDismiss = onDismiss,
        onDismissFinished = {},
        maxHeight = null,
        dropdownColors = DropdownDefaults.dropdownColors(),
        renderInRootScaffold = true,
    )
}

@Composable
private fun moreMenuItem(
    label: Int,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
): DropdownItem = DropdownItem(
    text = stringResource(label),
    enabled = enabled,
    icon = { iconModifier ->
        Icon(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            modifier = iconModifier.size(22.dp),
        )
    },
    onClick = onClick,
)

/** 悬浮形态入场时的起始缩放，退场方向与此相反。 */
private const val FloatingBarEnterScale = 0.08f

/** 批量栏自身的进出：位移与透明度共用一条进度，退场先加模糊再收起。 */
private class BarTransition(
    private val animationsDisabled: Boolean,
    private val floatingForm: Boolean,
) {
    val progress = Animatable(0f)
    val blur = Animatable(0f)

    private fun millis(duration: Int): Int = if (animationsDisabled) 0 else duration

    suspend fun enter() {
        val duration = millis(AppManagerMotion.STANDARD_BAR_MS)
        coroutineScope {
            launch { blur.animateTo(0f, tween(durationMillis = duration, easing = FastOutSlowInEasing)) }
            progress.animateTo(1f, tween(durationMillis = duration, easing = FastOutSlowInEasing))
        }
    }

    suspend fun exit() {
        coroutineScope {
            if (floatingForm) {
                launch {
                    blur.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = millis(AppManagerMotion.BATCH_BAR_EXIT_BLUR_MS),
                            easing = LinearEasing,
                        ),
                    )
                }
            }
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = millis(
                        if (floatingForm) AppManagerMotion.BATCH_BAR_EXIT_SLIDE_MS
                        else AppManagerMotion.STANDARD_BAR_MS,
                    ),
                    easing = FastOutSlowInEasing,
                ),
            )
        }
    }
}

@Composable
private fun actionIcon(action: FileBatchAction): ImageVector = when (action) {
    FileBatchAction.EXPORT -> MiuixIcons.Download
    FileBatchAction.MOVE -> MiuixIcons.MoveFile
    FileBatchAction.DELETE -> MiuixIcons.Delete
    FileBatchAction.COPY -> MiuixIcons.Copy
    FileBatchAction.MORE -> MiuixIcons.MoreCircle
    FileBatchAction.RENAME -> MiuixIcons.Edit
    FileBatchAction.DETAILS -> MiuixIcons.Info
    FileBatchAction.PREVIEW -> MiuixIcons.Show
}

private fun actionLabel(action: FileBatchAction): Int = when (action) {
    FileBatchAction.EXPORT -> R.string.fm_action_export
    FileBatchAction.MOVE -> R.string.fm_action_move
    FileBatchAction.DELETE -> R.string.fm_action_delete
    FileBatchAction.COPY -> R.string.fm_action_copy
    FileBatchAction.MORE -> R.string.app_manager_more
    FileBatchAction.RENAME -> R.string.fm_rename
    FileBatchAction.DETAILS -> R.string.fm_file_details
    FileBatchAction.PREVIEW -> R.string.fm_cd_preview
}
