package io.github.miuzarte.scrcpyforandroid.pages.filemanager

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.ui.confirm
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

/**
 * 目标目录浮层里的新建文件夹弹窗：预填「新建文件夹」并整段选中，进场后自动弹输入法。
 *
 * 失败原因走 [error] 显示在输入框下方：弹窗是独立窗口，会盖住它下面所有提示条，
 * 只有弹窗里的内容看得见。创建失败时弹窗不关，改动名称即清掉失败原因。
 * 每次打开都从默认名开始，不沿用上一次输入。
 */
@Composable
internal fun NewFolderDialog(
    show: Boolean,
    busy: Boolean,
    error: String?,
    onClearError: () -> Unit,
    onDismissRequest: () -> Unit,
    onConfirm: (name: String) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val defaultName = stringResource(R.string.fm_label_new_folder)
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    var textFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(defaultName, TextRange(0, defaultName.length)))
    }

    LaunchedEffect(show) {
        if (!show) return@LaunchedEffect
        textFieldValue = TextFieldValue(defaultName, TextRange(0, defaultName.length))
        // 弹窗有进场动画：立即抢焦点会落在动画开始前的布局上，等动画推进后再要键盘
        delay(150)
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    OverlayDialog(
        show = show,
        title = defaultName,
        onDismissRequest = { if (!busy) onDismissRequest() },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical)) {
            TextField(
                value = textFieldValue,
                onValueChange = {
                    textFieldValue = it
                    onClearError()
                },
                modifier = Modifier.focusRequester(focusRequester),
                label = stringResource(R.string.fm_label_new_folder),
                useLabelAsPlaceholder = true,
                readOnly = busy,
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
                        if (busy) return@TextButton
                        haptic.contextClick()
                        onDismissRequest()
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(R.string.button_confirm),
                    onClick = {
                        if (busy) return@TextButton
                        haptic.confirm()
                        onConfirm(textFieldValue.text)
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}


/**
 * 文件详情里的改名弹窗：预填当前名字并选中主干（扩展名留在选区外），进场后自动弹输入法。
 *
 * 改名失败时弹窗不关，改动名称即清掉失败原因。
 */
@Composable
internal fun RenameEntryDialog(
    show: Boolean,
    initialName: String,
    error: String?,
    onClearError: () -> Unit,
    onDismissRequest: () -> Unit,
    onConfirm: (name: String) -> Unit,
    submitting: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    var textFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialName, initialNameSelection(initialName)))
    }

    LaunchedEffect(show, initialName) {
        if (!show) return@LaunchedEffect
        textFieldValue = TextFieldValue(initialName, initialNameSelection(initialName))
        // 弹窗有进场动画：立即抢焦点会落在动画开始前的布局上，等动画推进后再要键盘
        delay(150)
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    OverlayDialog(
        show = show,
        title = stringResource(R.string.fm_rename),
        onDismissRequest = { if (!submitting) onDismissRequest() },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical)) {
            TextField(
                value = textFieldValue,
                onValueChange = {
                    textFieldValue = it
                    onClearError()
                },
                modifier = Modifier.focusRequester(focusRequester),
                label = stringResource(R.string.fm_rename),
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
                    text = stringResource(R.string.button_confirm),
                    onClick = {
                        if (submitting) return@TextButton
                        haptic.confirm()
                        onConfirm(textFieldValue.text)
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

/** 改名时的初始选区：只选中主干，留在末段扩展名之前。 */
private fun initialNameSelection(name: String): TextRange {
    val dot = name.lastIndexOf('.')
    return TextRange(0, if (dot > 0) dot else name.length)
}
