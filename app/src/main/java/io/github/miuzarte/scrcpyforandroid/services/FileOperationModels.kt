package io.github.miuzarte.scrcpyforandroid.services

import kotlinx.coroutines.CompletableDeferred

/** 批量文件操作类型：决定目标目录浮层的标题，以及确认后的执行动作。 */
internal enum class FileOpKind {
    MOVE,
    COPY,
}

/** 目标目录里已经存在同名条目时，对这一个条目的处理方式。 */
internal enum class ConflictAction {
    RENAME,
    REPLACE,
    SKIP,
}

/** 冲突弹窗的回答：处理方式 + 是否对本次剩余的所有冲突沿用。 */
internal data class ConflictDecision(
    val action: ConflictAction,
    val applyToAll: Boolean,
)

/**
 * 等待用户回答的一次冲突。[deferred] 只有一次回答机会，弹窗关掉时按跳过完成，
 * 保证执行协程不会因为界面消失而卡住。
 *
 * [targetIsDirectory] 表示冲突目标当前是目录：替换会永久删除目录内全部内容，
 * 弹窗需要把这一点明确展示给用户。
 *
 * [replaceAllowed] 为 false 时不能替换：冲突对象就是源本身（复制到条目所在目录），
 * 替换没有意义，且备份改名会让源路径暂时消失。
 */
internal data class PendingConflict(
    val name: String,
    val targetIsDirectory: Boolean,
    val replaceAllowed: Boolean = true,
    val deferred: CompletableDeferred<ConflictDecision>,
)

/** 批量移动、复制与删除的进度：按项推进，进度条只反映已完成项占总项数的比例。 */
internal data class FileTransferProgress(
    val active: Boolean = false,
    val label: String = "",
    val index: Int = 0,
    val count: Int = 0,
    val deleting: Boolean = false,
) {
    val fraction: Float?
        get() = if (count <= 0) null else ((index - 1).coerceAtLeast(0).toFloat() / count).coerceIn(0f, 1f)
}
