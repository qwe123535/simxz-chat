package com.simplechat.app.data

import android.content.Context
import com.simplechat.app.db.AppDatabase
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 存储占用统计与清理。
 *
 * 只做两件事：**算清楚**（数据库 / 附件 / 残留 / 缓存各占多少）和**清掉可清的**。
 *
 * ### 清理范围是刻意收窄的
 *
 * 只删两类东西：
 * 1. `filesDir/attachments/` 里**没有任何消息引用**的文件（删会话、换版本、导入失败
 *    留下的残渣 —— 它们永远不会再被显示，但一直占着地方）；
 * 2. `cacheDir` 下的临时文件（导入暂存、截图、缩略图）。
 *
 * **不动数据库、不动仍在引用的附件。** 后者是用户对话里的图片，
 * 删了会在聊天记录里变成"原件缺失"—— 那不是清理，那是数据丢失。
 * 想要更彻底的空间回收，得走「导出备份 → 清空全部数据」，那条路有确认弹窗。
 */
object StorageUsage {

    /** 数据库文件名，与 `AppDatabase.build` 的默认值一致。 */
    private const val DATABASE_NAME = "simplechat.db"

    /** 一次测量的结果。全部是字节数。 */
    data class Report(
        val databaseBytes: Long,
        /** 附件目录里**仍被引用**的部分 —— 只显示，不清理。 */
        val attachmentBytes: Long,
        /** 附件目录里没人引用的残留。 */
        val orphanBytes: Long,
        val orphanCount: Int,
        /** 临时缓存目录。 */
        val cacheBytes: Long,
    ) {
        /** 这次清理能释放的字节数。 */
        val cleanableBytes: Long get() = orphanBytes + cacheBytes
    }

    suspend fun measure(context: Context, db: AppDatabase): Report = withContext(Dispatchers.IO) {
        val referenced = referencedNames(context, db)
        val dir = attachmentDir(context)

        var kept = 0L
        var orphanBytes = 0L
        var orphanCount = 0
        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            if (file.name in referenced) {
                kept += file.length()
            } else {
                orphanBytes += file.length()
                orphanCount++
            }
        }

        Report(
            databaseBytes = databaseBytes(context),
            attachmentBytes = kept,
            orphanBytes = orphanBytes,
            orphanCount = orphanCount,
            cacheBytes = directoryBytes(context.cacheDir),
        )
    }

    /**
     * 执行清理，返回实际释放的字节数。
     *
     * 重新算一遍引用集而不是复用界面上那份快照：用户可能在这之间又发了消息。
     */
    suspend fun clear(context: Context, db: AppDatabase): Long = withContext(Dispatchers.IO) {
        val referenced = referencedNames(context, db)
        var freed = 0L

        attachmentDir(context).listFiles()?.forEach { file ->
            if (file.isFile && file.name !in referenced) {
                freed += file.length()
                if (!file.delete()) freed -= file.length()
            }
        }

        context.cacheDir.listFiles()?.forEach { file ->
            freed += directoryBytes(file)
            if (deleteTree(file)) {
                // 删掉了才算数（已加过大小）
            } else {
                freed -= directoryBytes(file)
            }
        }

        freed.coerceAtLeast(0L)
    }

    /**
     * 被任何一条消息引用的落盘文件名。
     *
     * 两处真相必须**取并集**：`messages.attachments` 是正文里的引用；
     * `attachment_refs` 是导入 / 分叉时单独登记的那份（为了删会话时不去读几 MB 的大列）。
     * 只看前者会把"引用只登记在附件表里"的图当成孤儿删掉 —— 那是用户还在看的图片，
     * 数据丢失比留几张孤儿文件严重得多，所以宁可多留，也不能少算引用。
     */
    private suspend fun referencedNames(context: Context, db: AppDatabase): Set<String> =
        (
            db.messageDao().allAttachmentBlobs()
                .flatMap { Attachments.decode(it) }
                .mapNotNull { it.path?.takeIf { path -> path.isNotBlank() } } +
                db.attachmentRefDao().allPaths()
                    .mapNotNull { it.takeIf { path -> path.isNotBlank() } }
            ).toSet()

    // ── 启动期孤儿回收 ────────────────────────────────────────

    /**
     * 两次启动期回收之间至少隔多久。
     *
     * 回收本身要把**全部**消息的附件列读一遍，这在几千条会话的库上是实打实的 IO。
     * 孤儿文件只会在"进程在删除中途被杀"这种极端情况下产生，攒着不会坏事 ——
     * 所以七天一次足够，不值得每次冷启动都扫。
     */
    private const val SweepIntervalMs = 7L * 24 * 60 * 60 * 1000

    /**
     * 文件至少要多旧才允许被当成孤儿删掉。
     *
     * 这一条是**防误删**的：导入时先落盘、后登记引用，中间有一个窗口期 ——
     * 此刻正在导入的那张图，文件在、引用还没写进库。给它一小时的宽限，
     * 那个窗口期里启动的任何一次回收都不会碰到它。
     */
    private const val SweepMinAgeMs = 60L * 60 * 1000

    private const val SweepPrefs = "storage_gc"
    private const val SweepPrefsKey = "last_sweep_at"

    /**
     * 启动期回收**没人引用的落盘图片**（`TODO.md` 里「落盘图片没有启动期 GC」）。
     *
     * 正常删除路径（[ChatRepository.deleteConversations]）会连文件一起清；
     * 但进程在删除中途被杀时，库里的引用没了、文件还在 —— 它们永远不会再被显示，
     * 却一直占着空间，而且用户点「清理」才想得起来。
     *
     * 只删 `filesDir/attachments/` 下**超过一小时未被修改**且**没有任何消息引用**的文件：
     * 不碰数据库、不碰仍在引用的图、不碰刚落盘还在登记的图。
     *
     * 返回释放的字节数；没到间隔或没有可删的就返回 0。
     *
     * [database] 是**懒取**的：节流没到就不该碰数据库 —— 打开 Room 是有成本的，
     * 而绝大多数冷启动都会在第一步就返回。
     */
    suspend fun sweepOrphans(
        context: Context,
        database: () -> AppDatabase,
        now: Long = System.currentTimeMillis(),
    ): Long = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(SweepPrefs, Context.MODE_PRIVATE)
        val last = prefs.getLong(SweepPrefsKey, 0L)
        if (!sweepDue(last, now)) return@withContext 0L

        val referenced = referencedNames(context, database())
        var freed = 0L
        attachmentDir(context).listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            if (!sweepable(file.name, file.lastModified(), referenced, now)) return@forEach
            val size = file.length()
            if (file.delete()) freed += size
        }
        prefs.edit().putLong(SweepPrefsKey, now).apply()
        freed
    }

    /**
     * 该不该扫。
     *
     * [last] 是上次扫完的时间戳，0 表示从没扫过（新装 / 清过数据）。
     * **时钟回拨**（用户手动改时间、换时区后系统时间倒退）会让 `last > now`：
     * 此时如果按 `now - last < interval` 算，差值变成负数，就永远等不到下一次扫描。
     * 所以 `last > now` 一律当作"该扫了"。
     */
    internal fun sweepDue(last: Long, now: Long): Boolean = last <= 0L || last > now || now - last >= SweepIntervalMs

    /**
     * 这个文件能不能删。
     *
     * 三个条件缺一不可：不在引用集合里、不是刚落的盘、名字不是空。
     * 抽成纯函数是为了能测 —— 这里判错的后果是**删掉用户还在用的图片**。
     */
    internal fun sweepable(name: String, lastModified: Long, referenced: Set<String>, now: Long): Boolean =
        name.isNotBlank() && name !in referenced && now - lastModified >= SweepMinAgeMs

    private fun attachmentDir(context: Context): File = File(context.filesDir, "attachments")

    /** 数据库本体 + `-wal` / `-shm` 边车文件。 */
    private fun databaseBytes(context: Context): Long {
        val path = context.getDatabasePath(DATABASE_NAME)
        val base = path.parentFile ?: return 0L
        return listOf(path, File(base, "$DATABASE_NAME-wal"), File(base, "$DATABASE_NAME-shm"))
            .sumOf { it.takeIf { file -> file.isFile }?.length() ?: 0L }
    }

    private fun directoryBytes(root: File): Long {
        if (!root.exists()) return 0L
        if (root.isFile) return root.length()
        return root.listFiles()?.sumOf { directoryBytes(it) } ?: 0L
    }

    /**
     * 人类可读的大小。
     *
     * 与 [Attachments.formatSize] 分开：那个吃 `Int`（单张图），这里要处理 GB 级的总量，
     * 而且 0 必须说"0 B"而不是"0.0 MB"。
     */
    fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format("%.0f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
        else -> String.format("%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
    }

    private fun deleteTree(root: File): Boolean {
        if (!root.exists()) return true
        if (root.isFile) return root.delete()
        root.listFiles()?.forEach { deleteTree(it) }
        return root.delete()
    }
}
