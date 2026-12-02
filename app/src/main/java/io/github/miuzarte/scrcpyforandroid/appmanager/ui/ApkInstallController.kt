package io.github.miuzarte.scrcpyforandroid.appmanager.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.appmanager.data.LocalApkInstall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 导出产物的安装请求：正常走 [LocalApkInstall.install]，缺少「安装未知应用」授权时先拉系统设置，
 * 回到前台后接着装一次，用户不必再点一次「安装」。
 *
 * 续装请求只在本进程内有效：进程重建后不替用户续一个陈旧请求，重新导出即可。
 */
internal class ApkInstallController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val scope: CoroutineScope,
    private val logTag: String,
    private val notify: (messageRes: Int, folderUri: Uri?) -> Unit,
) {
    private var pendingUri: Uri? = null
    private var pendingFolder: Uri? = null
    private var pendingContent: Uri? = null
    // 复制期间再点一次「安装」会叠出第二次复制与第二个安装器，用这个短命标记挡住
    private var inFlight = false

    /** 清掉待续装的请求：成功、拒绝或失败之后都不再重试。 */
    private fun clearPending() {
        pendingUri = null
        pendingFolder = null
        pendingContent = null
    }

    /** 拉起安装器；[folderUri] 只用于失败时给「打开」兜底。 */
    fun install(uri: Uri, folderUri: Uri? = null, reopenSettings: Boolean = true) {
        if (inFlight) {
            notify(R.string.app_manager_export_install_preparing, null)
            return
        }
        inFlight = true
        if (reopenSettings) notify(R.string.app_manager_export_install_preparing, null)
        scope.launch {
            var resumeRetry = false
            try {
                when (
                    val outcome = LocalApkInstall.install(
                        context = context,
                        source = uri,
                        isForeground = {
                            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        },
                    )
                ) {
                    LocalApkInstall.Outcome.Started -> clearPending()

                    is LocalApkInstall.Outcome.Deferred -> {
                        // 复制结束时页面已在后台：系统会丢弃这次启动，留到回前台再拉起
                        pendingUri = uri
                        pendingFolder = folderUri
                        pendingContent = outcome.contentUri
                        resumeRetry = lifecycleOwner.lifecycle.currentState
                            .isAtLeast(Lifecycle.State.RESUMED)
                    }

                    LocalApkInstall.Outcome.NeedsPermission -> {
                        // 从设置页回来仍没授权：丢掉这次请求，别再把它顶回设置页
                        if (!reopenSettings) {
                            clearPending()
                            notify(R.string.app_manager_export_install_denied, folderUri)
                            return@launch
                        }
                        pendingUri = uri
                        pendingFolder = folderUri
                        pendingContent = null
                        val opened = runCatching {
                            context.startActivity(LocalApkInstall.permissionSettingsIntent(context))
                        }.isSuccess
                        if (!opened) {
                            clearPending()
                            notify(R.string.app_manager_export_install_failed, folderUri)
                        }
                    }

                    is LocalApkInstall.Outcome.Failed -> {
                        Log.w(logTag, "install exported apk failed: ${outcome.reason}")
                        clearPending()
                        notify(R.string.app_manager_export_install_failed, folderUri)
                    }
                }
            } finally {
                inFlight = false
            }
            // 复制还没结束用户就回来了：ON_RESUME 会被单飞标记挡住，这里补一次拉起
            if (resumeRetry) continuePending()
        }
    }

    /** 回页后继续待续装的请求：有暂存件就只拉起安装器，只有源 uri 才重新复制。 */
    fun continuePending() {
        val content = pendingContent
        if (content != null) {
            if (inFlight) return
            inFlight = true
            scope.launch {
                try {
                    launchStaged(content)
                } finally {
                    inFlight = false
                }
            }
            return
        }
        pendingUri?.let { install(it, pendingFolder, reopenSettings = false) }
    }

    /** 暂存件已经在缓存里：只拉起安装器，不再复制一遍整包。 */
    private suspend fun launchStaged(content: Uri) {
        val folder = pendingFolder
        when (val outcome = LocalApkInstall.launch(context, content)) {
            LocalApkInstall.Outcome.Started -> clearPending()

            LocalApkInstall.Outcome.NeedsPermission -> {
                clearPending()
                notify(R.string.app_manager_export_install_denied, folder)
            }

            // 调用前已确认在前台，这个结果不会出现
            is LocalApkInstall.Outcome.Deferred -> Unit

            is LocalApkInstall.Outcome.Failed -> {
                Log.w(logTag, "resume exported apk install failed: ${outcome.reason}")
                clearPending()
                notify(R.string.app_manager_export_install_failed, folder)
            }
        }
    }

    /**
     * 从「安装未知应用」设置页回来：权限已给就接着装；没给则作废这次请求，
     * 免得多小时后用户从别处给了权限，一回到本页就被一个陈旧的 uri 顶进安装器。
     */
    fun onResume() {
        if (pendingUri == null && pendingContent == null) return
        val folder = pendingFolder
        if (LocalApkInstall.needsPermission(context)) {
            clearPending()
            notify(R.string.app_manager_export_install_denied, folder)
        } else {
            continuePending()
        }
    }
}

@Composable
internal fun rememberApkInstallController(
    notify: (messageRes: Int, folderUri: Uri?) -> Unit,
    logTag: String,
): ApkInstallController {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val notifyLatest = rememberUpdatedState(notify)
    val controller = remember(context, lifecycleOwner, scope, logTag) {
        ApkInstallController(
            context = context,
            lifecycleOwner = lifecycleOwner,
            scope = scope,
            logTag = logTag,
            notify = { messageRes, folderUri -> notifyLatest.value(messageRes, folderUri) },
        )
    }
    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) controller.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return controller
}
