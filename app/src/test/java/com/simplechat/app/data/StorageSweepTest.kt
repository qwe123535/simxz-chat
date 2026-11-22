package com.simplechat.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 启动期孤儿回收的两个判定：**什么时候扫** 和 **哪个文件能删**。
 *
 * 这两处判错的后果都很重：判早了一天扫十次（每次把全部消息的附件列读一遍），
 * 判松了删掉用户还在用的图。所以按纯函数钉住。
 */
class StorageSweepTest {

    private val hour = 60L * 60 * 1000
    private val day = 24 * hour

    // ── 什么时候扫 ───────────────────────────────────────────

    @Test
    fun `从没扫过就该扫`() {
        assertTrue(StorageUsage.sweepDue(last = 0L, now = 1_000_000L))
    }

    @Test
    fun `不到间隔不扫`() {
        val now = 100L * day
        assertFalse(StorageUsage.sweepDue(last = now - 6 * day, now = now))
    }

    @Test
    fun `刚好到间隔就扫`() {
        val now = 100L * day
        assertTrue(StorageUsage.sweepDue(last = now - 7 * day, now = now))
    }

    @Test
    fun `时钟回拨之后仍然会扫`() {
        // 用户把系统时间往回调了一年：last 比 now 还大。
        // 若按 now - last 算差值就成了负数，会永远等不到下一次扫描。
        val now = 10L * day
        assertTrue(StorageUsage.sweepDue(last = 375L * day, now = now))
    }

    // ── 哪个文件能删 ─────────────────────────────────────────

    @Test
    fun `老文件且没人引用就删`() {
        val now = 100L * day
        assertTrue(StorageUsage.sweepable("a.jpg", now - 2 * day, emptySet(), now))
    }

    @Test
    fun `有人引用就不删`() {
        val now = 100L * day
        assertFalse(StorageUsage.sweepable("a.jpg", now - 2 * day, setOf("a.jpg"), now))
    }

    @Test
    fun `刚落的盘不删`() {
        // 导入时先落盘、后登记引用，中间那个窗口期里文件在、引用还没写进库
        val now = 100L * day
        assertFalse(StorageUsage.sweepable("a.jpg", now - 10 * 60 * 1000, emptySet(), now))
    }

    @Test
    fun `满一小时就可以删`() {
        val now = 100L * day
        assertTrue(StorageUsage.sweepable("a.jpg", now - hour, emptySet(), now))
    }

    @Test
    fun `空名字不删`() {
        val now = 100L * day
        assertFalse(StorageUsage.sweepable("", now - 2 * day, emptySet(), now))
        assertFalse(StorageUsage.sweepable("   ", now - 2 * day, emptySet(), now))
    }
}
