package io.github.miuzarte.scrcpyforandroid.pages.filemanager

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.appmanager.data.LocalApkInstall
import io.github.miuzarte.scrcpyforandroid.appmanager.ui.exportViewIntent
import io.github.miuzarte.scrcpyforandroid.pages.ExportedFileTarget
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import kotlinx.coroutines.launch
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
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // 缺「安装未知应用」授权时先拉设置页，回页后续装一次；续装状态随本组合保存
    var pendingInstallUri by remember { mutableStateOf<Uri?>(null) }
    var pendingInstallContent by remember { mutableStateOf<Uri?>(null) }
    var installInFlight by remember { mutableStateOf(false) }

    fun clearPendingInstall() {
        pendingInstallUri = null
        pendingInstallContent = null
    }

    suspend fun launchStagedInstall(content: Uri) {
        when (val outcome = LocalApkInstall.launch(context, content)) {
            LocalApkInstall.Outcome.Started -> clearPendingInstall()

            is LocalApkInstall.Outcome.Failed -> {
                clearPendingInstall()
                AppRuntime.snackbar(R.string.app_manager_export_install_failed)
            }

            else -> Unit
        }
    }

    fun installApk(uri: Uri, reopenSettings: Boolean = true) {
        if (installInFlight) {
            AppRuntime.snackbar(R.string.app_manager_export_install_preparing)
            return
        }
        installInFlight = true
        if (reopenSettings) AppRuntime.snackbar(R.string.app_manager_export_install_preparing)
        scope.launch {
            var resumeRetry = false
            try {
                when (val outcome = LocalApkInstall.install(
                    context = context,
                    source = uri,
                    isForeground = {
                        lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    },
                )) {
                    LocalApkInstall.Outcome.Started -> clearPendingInstall()

                    is LocalApkInstall.Outcome.Deferred -> {
                        // 复制结束时页面已在后台：系统会丢弃这次启动，留到回前台再拉起
                        pendingInstallUri = uri
                        pendingInstallContent = outcome.contentUri
                        resumeRetry = lifecycleOwner.lifecycle.currentState
                            .isAtLeast(Lifecycle.State.RESUMED)
                    }

                    LocalApkInstall.Outcome.NeedsPermission -> {
                        // 从设置页回来仍没授权：丢掉这次请求，别再把它顶回设置页
                        if (!reopenSettings) {
                            clearPendingInstall()
                            AppRuntime.snackbar(R.string.app_manager_export_install_denied)
                            return@launch
                        }
                        pendingInstallUri = uri
                        pendingInstallContent = null
                        val opened = runCatching {
                            context.startActivity(LocalApkInstall.permissionSettingsIntent(context))
                        }.isSuccess
                        if (!opened) {
                            clearPendingInstall()
                            AppRuntime.snackbar(R.string.app_manager_export_install_failed)
                        }
                    }

                    is LocalApkInstall.Outcome.Failed -> {
                        clearPendingInstall()
                        AppRuntime.snackbar(R.string.app_manager_export_install_failed)
                    }
                }
            } finally {
                installInFlight = false
            }
            // 复制还没结束用户就回来了：ON_RESUME 会被单飞标记挡住，这里补一次拉起
            if (resumeRetry) pendingInstallContent?.let { launchStagedInstall(it) }
        }
    }

    fun continuePendingInstall() {
        val content = pendingInstallContent
        if (content != null) {
            if (installInFlight) return
            installInFlight = true
            scope.launch {
                try {
                    launchStagedInstall(content)
                } finally {
                    installInFlight = false
                }
            }
            return
        }
        pendingInstallUri?.let { installApk(it, reopenSettings = false) }
    }

    val continueInstallLatest by rememberUpdatedState<() -> Unit>({ continuePendingInstall() })
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
            if (pendingInstallUri == null && pendingInstallContent == null) {
                return@LifecycleEventObserver
            }
            if (LocalApkInstall.needsPermission(context)) {
                clearPendingInstall()
                AppRuntime.snackbar(R.string.app_manager_export_install_denied)
            } else {
                continueInstallLatest()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return { target ->
        val uri = contentUriFor(context, target)
        if (uri == null) {
            AppRuntime.snackbar(target.messageRes)
        } else if (target.fileName.isApkName()) {
            AppRuntime.snackbar(
                target.messageRes,
                actionLabelResId = R.string.app_manager_snackbar_install,
                onResult = { result ->
                    if (result == SnackbarResult.ActionPerformed) installApk(uri)
                },
            )
        } else {
            AppRuntime.snackbar(
                target.messageRes,
                actionLabelResId = R.string.app_manager_snackbar_open,
                onResult = { result ->
                    if (result == SnackbarResult.ActionPerformed &&
                        !openExported(context, uri, FilePreview.mimeTypeFor(target.fileName))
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

/** 按 MIME 拉起「打开方式」；没有应用能接时返回 false，由调用方提示失败。 */
private fun openExported(context: Context, uri: Uri, mimeType: String): Boolean = runCatching {
    val intent = exportViewIntent(uri, mimeType)
    // Resolver 总能解析 ACTION_CHOOSER：先看内层 intent 的候选，才判得出没有应用能接
    val candidates = context.packageManager.queryIntentActivities(
        intent,
        PackageManager.MATCH_DEFAULT_ONLY,
    )
    if (candidates.isEmpty()) return@runCatching false
    context.startActivity(
        Intent.createChooser(intent, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )
    true
}.getOrDefault(false)
