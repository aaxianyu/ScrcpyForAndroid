package io.github.miuzarte.scrcpyforandroid.ui.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.rememberGlassPressState
import top.yukonga.miuix.kmp.basic.BreadcrumbBarColors
import top.yukonga.miuix.kmp.basic.BreadcrumbBarDefaults
import top.yukonga.miuix.kmp.basic.BreadcrumbItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollHorizontal

/**
 * 可横向滚动的路径胶囊条：高亮项自动滚到中间，胶囊自身带一个材质槽。
 *
 * @param segmentModifier 作用在每个胶囊自身的圆形裁剪之外，材质与投影因此能画出胶囊轮廓；
 *   传进来的材质需要自己按胶囊形状裁剪。参数为该项是否高亮、整个面包屑是否可点击。
 * @param pressScale 按下时胶囊材质层放大，文字保持原尺寸；关闭时退回水波纹反馈。
 */
@Composable
fun PathBreadcrumbBar(
    items: List<BreadcrumbItem>,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    highlightIndex: Int = items.lastIndex,
    enabled: Boolean = true,
    colors: BreadcrumbBarColors = BreadcrumbBarDefaults.breadcrumbBarColors(),
    insideMargin: PaddingValues = BreadcrumbBarDefaults.InsideMargin,
    itemMaxWidth: Dp = BreadcrumbBarDefaults.ItemMaxWidth,
    segmentModifier: (highlighted: Boolean, enabled: Boolean) -> Modifier = { _, _ -> Modifier },
    pressScale: Boolean = false,
) {
    val currentOnItemClick by rememberUpdatedState(onItemClick)
    val listState = rememberLazyListState()
    val hasHighlight = highlightIndex in items.indices
    var lastSettledHighlightIndex by remember(listState) { mutableIntStateOf(-1) }

    LaunchedEffect(highlightIndex, items.size, listState) {
        if (!hasHighlight) return@LaunchedEffect
        val animate = lastSettledHighlightIndex >= 0 && lastSettledHighlightIndex != highlightIndex
        listState.centerItem(highlightIndex, animate)
        lastSettledHighlightIndex = highlightIndex
    }

    val hasScrollRange by remember(listState) {
        derivedStateOf {
            listState.canScrollBackward || listState.canScrollForward
        }
    }
    val reverseScrolling by remember(listState) {
        derivedStateOf { listState.layoutInfo.reverseLayout }
    }
    val layoutDirection = LocalLayoutDirection.current
    val reverseDirection = ScrollableDefaults.reverseDirection(
        layoutDirection = layoutDirection,
        orientation = Orientation.Horizontal,
        reverseScrolling = reverseScrolling,
    )
    val nestedScrollConnection = remember(listState, reverseDirection) {
        PathBreadcrumbNestedScrollConnection(listState, reverseDirection)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollConnection)
            .overScrollHorizontal(
                nestedScrollToParent = false,
                isEnabled = { hasScrollRange },
            ),
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .height(
                    BreadcrumbBarDefaults.ItemHeight +
                        insideMargin.calculateTopPadding() +
                        insideMargin.calculateBottomPadding(),
                ),
            contentPadding = PaddingValues(
                start = insideMargin.calculateLeftPadding(layoutDirection),
                end = insideMargin.calculateRightPadding(layoutDirection),
            ),
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.CenterVertically,
            overscrollEffect = null,
            userScrollEnabled = hasScrollRange,
        ) {
            itemsIndexed(items) { index, item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PathCapsule(
                        text = item.text ?: item.path,
                        highlighted = hasHighlight && index == highlightIndex,
                        enabled = enabled,
                        colors = colors,
                        itemMaxWidth = itemMaxWidth,
                        segmentModifier = segmentModifier,
                        pressScale = pressScale,
                        onClick = { currentOnItemClick(index) },
                    )
                    if (index < items.lastIndex) {
                        PathSeparator(
                            color = if (enabled) colors.separatorColor else colors.disabledColor,
                        )
                    }
                }
            }
        }
    }
}

/** 按压放大的直径增量：胶囊宽度随文字变化，按比例放大会让长路径横向压到相邻分隔符。 */
private val CapsulePressGrowth = 3.6.dp

@Composable
private fun PathCapsule(
    text: String,
    highlighted: Boolean,
    enabled: Boolean,
    colors: BreadcrumbBarColors,
    itemMaxWidth: Dp,
    segmentModifier: (highlighted: Boolean, enabled: Boolean) -> Modifier,
    pressScale: Boolean,
    onClick: () -> Unit,
) {
    val backgroundColor = when {
        !enabled -> colors.disabledBackgroundColor
        highlighted -> colors.highlightBackgroundColor
        else -> colors.backgroundColor
    }
    val textColor = when {
        !enabled -> colors.disabledColor
        highlighted -> colors.highlightColor
        else -> colors.color
    }
    val pressState = rememberGlassPressState(enabled = enabled && pressScale)
    Box(
        modifier = Modifier
            .height(BreadcrumbBarDefaults.ItemHeight)
            .widthIn(max = itemMaxWidth)
            .then(pressState?.gestureModifier ?: Modifier)
            // 放大后的材质要越过胶囊轮廓，圆裁剪只在水波纹反馈时使用
            .then(if (pressState == null) Modifier.clip(CircleShape) else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = if (pressState == null) LocalIndication.current else null,
                enabled = enabled,
                onClickLabel = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val growth = CapsulePressGrowth.toPx() * (pressState?.pressProgress?.value ?: 0f)
                    scaleX = 1f + if (size.width > 0f) growth / size.width else 0f
                    scaleY = 1f + if (size.height > 0f) growth / size.height else 0f
                }
                .then(segmentModifier(highlighted, enabled))
                .background(backgroundColor, CircleShape),
        )
        Text(
            text = text,
            color = textColor,
            fontSize = MiuixTheme.textStyles.body2.fontSize,
            fontWeight = if (highlighted) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = BreadcrumbBarDefaults.ItemHorizontalPadding),
        )
    }
}

@Composable
private fun PathSeparator(
    color: Color,
) {
    val layoutDirection = LocalLayoutDirection.current
    Image(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .size(width = 10.dp, height = 16.dp)
            .graphicsLayer {
                scaleX = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
            },
        imageVector = MiuixIcons.Basic.ArrowRight,
        contentDescription = null,
        colorFilter = ColorFilter.tint(color),
    )
}

private suspend fun LazyListState.centerItem(index: Int, animate: Boolean) {
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) {
        scrollToItem(index)
    }
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2f
    val itemCenter = item.offset + item.size / 2f
    val delta = itemCenter - viewportCenter
    if (animate) {
        animateScrollBy(delta)
    } else {
        scrollBy(delta)
    }
}

private class PathBreadcrumbNestedScrollConnection(
    private val listState: LazyListState,
    private val reverseDirection: Boolean,
) : NestedScrollConnection {
    private fun canConsume(delta: Float): Boolean {
        val logicalDelta = if (reverseDirection) -delta else delta
        return when {
            logicalDelta > 0f -> listState.canScrollForward
            logicalDelta < 0f -> listState.canScrollBackward
            else -> false
        }
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = if (canConsume(available.x)) Offset(available.x, 0f) else Offset.Zero

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity = if (canConsume(available.x)) Velocity(available.x, 0f) else Velocity.Zero
}
