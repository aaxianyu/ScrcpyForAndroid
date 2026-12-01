package io.github.miuzarte.scrcpyforandroid.pages.filemanager

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.services.ConflictAction
import io.github.miuzarte.scrcpyforandroid.services.FileTransferProgress
import io.github.miuzarte.scrcpyforandroid.services.PendingConflict
import io.github.miuzarte.scrcpyforandroid.ui.DialogHeading
import io.github.miuzarte.scrcpyforandroid.ui.confirm
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

/**
 * 目标目录已有同名条目时的处理选择：重命名、替换、跳过，三行各占整宽，
 * 「应用至全部」勾选后本次剩余文件冲突不再追问；目录目标的替换始终逐个确认。
 *
 * 关掉弹窗（返回键 / 点空白）按跳过处理，且不沿用至全部：误关掉时最保守的行为是不动目标目录。
 * 冲突对象就是源本身时「替换」置灰，见 [PendingConflict.replaceAllowed]。
 */
@Composable
internal fun FileConflictDialog(
    conflict: PendingConflict?,
    onResolve: (ConflictAction, Boolean) -> Unit,
) {
    if (conflict == null) return
    val haptic = LocalHapticFeedback.current
    var applyToAll by remember(conflict) { mutableStateOf(false) }

    OverlayDialog(
        show = true,
        onDismissRequest = { onResolve(ConflictAction.SKIP, false) },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
        ) {
            DialogHeading(
                title = stringResource(R.string.fm_conflict_title),
                summary = stringResource(
                    if (conflict.targetIsDirectory) R.string.fm_conflict_summary_directory
                    else R.string.fm_conflict_summary,
                    conflict.name,
                ),
            )
            if (!conflict.targetIsDirectory) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { applyToAll = !applyToAll }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        state = if (applyToAll) ToggleableState.On else ToggleableState.Off,
                        onClick = null,
                    )
                    Spacer(modifier = Modifier.width(UiSpacing.MediumLarge))
                    Text(text = stringResource(R.string.fm_conflict_apply_all))
                }
            }
            TextButton(
                text = stringResource(R.string.fm_conflict_rename),
                onClick = {
                    haptic.confirm()
                    onResolve(ConflictAction.RENAME, applyToAll)
                },
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                text = stringResource(R.string.fm_conflict_replace),
                onClick = {
                    haptic.confirm()
                    onResolve(ConflictAction.REPLACE, applyToAll)
                },
                enabled = conflict.replaceAllowed,
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                text = stringResource(R.string.fm_conflict_skip),
                onClick = {
                    haptic.contextClick()
                    onResolve(ConflictAction.SKIP, applyToAll)
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * 批量移动、复制与删除的进度：说明当前项与第几项，进度条按已完成的项推进。
 *
 * 返回键与点空白都不关弹窗，只有「取消」按钮会中断，避免误触让半途的移动停在一半。
 */
@Composable
internal fun FileTransferDialog(
    progress: FileTransferProgress,
    onCancel: () -> Unit,
) {
    if (!progress.active) return
    val liveProgress by rememberUpdatedState(progress)

    OverlayDialog(
        show = true,
        onDismissRequest = {},
    ) {
        val p = liveProgress
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DialogHeading(
                title = stringResource(if (p.deleting) R.string.fm_deleting else R.string.fm_transferring),
                summary = p.label,
            )
            LinearProgressIndicator(
                progress = p.fraction,
                modifier = Modifier.fillMaxWidth(),
            )
            if (p.count > 1) {
                Text(
                    text = stringResource(R.string.app_manager_transfer_count, p.index, p.count),
                    fontSize = 13.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                )
            }
            TextButton(
                text = stringResource(R.string.app_manager_transfer_cancel),
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
