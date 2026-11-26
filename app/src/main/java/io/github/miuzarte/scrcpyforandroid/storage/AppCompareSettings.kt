package io.github.miuzarte.scrcpyforandroid.storage

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.StateFlow

/**
 * 应用对比里被忽略的包名，全局一份：不区分设备，也不区分方向。
 * 忽略只影响「版本更新」的候选行，单边安装列表照常列出。
 */
class AppCompareSettings(context: Context): Settings(context, "AppCompareSettings") {
    companion object {
        private val IGNORED_PACKAGES = Pair(
            stringSetPreferencesKey("ignored_packages"),
            emptySet(),
        )
    }

    val ignoredPackages: StateFlow<Set<String>> = createBundleState { it.read(IGNORED_PACKAGES) }

    // 读-改-写在同一事务内：连点两行的「忽略」不会互相覆盖
    suspend fun setIgnored(packageName: String, ignored: Boolean) {
        dataStore.edit { preferences ->
            val current = preferences.read(IGNORED_PACKAGES)
            val next = if (ignored) current + packageName else current - packageName
            if (next != current) preferences[IGNORED_PACKAGES.key] = next
        }
    }
}
