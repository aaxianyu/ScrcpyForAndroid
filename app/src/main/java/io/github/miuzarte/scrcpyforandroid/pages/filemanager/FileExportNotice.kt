package io.github.miuzarte.scrcpyforandroid.pages.filemanager

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.openExportTarget
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.rememberApkInstallController
import io.github.miuzarte.scrcpyforandroid.pages.ExportedFileTarget
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import top.yukonga.miuix.kmp.basic.SnackbarResult

/**
 * 导出单个文件后的提示：产物能装能开时给提示条配一个动作按钮。
 *
 * apk 交给本机系统安装器（缺「安装未知应用」授权时先拉设置页，回页续装一次）；
 * 其他文件走「打开方式」，由用户挑应用。导出到公共目录的产物只有落盘路径、
 * 存进保存框的只有 SAF uri，动作按钮对两者都要能用。
 */
@Composable
internal fun rememberExportedFileNotice(): (ExportedFileTarget) -> Unit {
    val context = LocalContext.current
    val apkInstall = rememberApkInstallController(
        notify = { messageRes, _ -> AppRuntime.snackbar(messageRes) },
        logTag = "FileExportNotice",
    )

    return { target ->
        val uri = contentUriFor(context, target)
        if (uri == null) {
            AppRuntime.snackbar(target.messageRes)
        } else if (target.fileName.isApkName()) {
            AppRuntime.snackbar(
                target.messageRes,
                actionLabelResId = R.string.app_manager_snackbar_install,
                onResult = { result ->
                    if (result == SnackbarResult.ActionPerformed) apkInstall.install(uri)
                },
            )
        } else {
            AppRuntime.snackbar(
                target.messageRes,
                actionLabelResId = R.string.app_manager_snackbar_open,
                onResult = { result ->
                    if (result == SnackbarResult.ActionPerformed &&
                        !openExportTarget(context, uri, FilePreview.mimeTypeFor(target.fileName))
                    ) {
                        AppRuntime.snackbar(R.string.app_manager_export_open_failed)
                    }
                },
            )
        }
    }
}

/** 落盘文件先转成 content uri 才交得出去；存进保存框的产物本身就是 uri。 */
private fun contentUriFor(context: Context, target: ExportedFileTarget): Uri? {
    val file = target.file ?: return target.uri
    return runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()
}

/** 扩展名判定用不区分大小写：设备上的 apk 也可能是 .APK。 */
private fun String.isApkName(): Boolean =
    substringAfterLast('.', "").equals("apk", ignoreCase = true)
