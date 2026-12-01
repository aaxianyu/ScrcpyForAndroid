package io.github.miuzarte.scrcpyforandroid.services

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 预热结果的有效期：超过后不再采用，很久以前的目录不能当成当前内容。 */
private const val PRELOAD_TTL_MS = 120_000L

/** 连接后预热的首个目录：来自哪台设备、目录路径、条目与生成时刻。 */
internal data class FirstDirectorySnapshot(
    val address: String,
    val path: String,
    val entries: List<RemoteFileEntry>,
    val createdAt: Long,
) {
    fun isUsableFor(address: String, now: Long): Boolean =
        this.address == address && now - createdAt in 0..PRELOAD_TTL_MS
}

/**
 * 连接建立后立即解析主外部存储并列出首个目录，文件页首次打开直接用这份结果，
 * 不必再等一次目录探测加一次 [FileManagerService.listDirectory] 的往返。
 *
 * 结果按设备地址隔离：断开或换设备立即作废，避免把上一台设备的内容用到新设备上。
 */
internal object FileManagerPreload {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var snapshot: FirstDirectorySnapshot? = null

    private var warmUpJob: Job? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            AppRuntime.currentDeviceAddress.collect { address ->
                if (address == null) {
                    warmUpJob?.cancel()
                    warmUpJob = null
                    snapshot = null
                } else {
                    warmUp(address)
                }
            }
        }
    }

    private fun warmUp(address: String) {
        warmUpJob?.cancel()
        snapshot = null
        warmUpJob = scope.launch {
            // 探测前确认当前地址仍是发起时的地址：探测期间换设备时，这份结果属于旧设备
            val probedAddress = address
            if (AppRuntime.currentDeviceAddress.value != probedAddress) return@launch
            val path = try {
                FileManagerService.resolveInitialDirectory()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return@launch
            }
            val entries = try {
                FileManagerService.listDirectory(path)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return@launch
            }
            // 探测期间断开或换了设备，旧结果不能落到当前设备上
            if (AppRuntime.currentDeviceAddress.value != probedAddress) return@launch
            snapshot = FirstDirectorySnapshot(
                address = probedAddress,
                path = path,
                entries = entries,
                createdAt = System.currentTimeMillis(),
            )
        }
    }

    /** 页面取用：地址匹配且未过期才返回。取用后作废，同一份结果不会被反复当成最新内容。 */
    fun consume(address: String, now: Long = System.currentTimeMillis()): FirstDirectorySnapshot? {
        val current = snapshot ?: return null
        snapshot = null
        return current.takeIf { it.isUsableFor(address, now) }
    }
}
