package com.simplechat.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「覆盖同名」的身份核对：标题相同**且**开头相同才算同一条。
 *
 * 这一处判错的后果是**无声的**：导入一份备份，本机一条不相干的同名会话被删掉，
 * 界面上只表现为"会话少了一条"，没有任何报错。所以按纯函数钉住。
 */
class OpeningMatchTest {

    @Test
    fun `开头一样就是同一条`() {
        assertTrue(openingMatches("帮我写个周报", "帮我写个周报"))
    }

    @Test
    fun `同名但开头不同就不是同一条`() {
        // 两个人都把会话叫《周末计划》，但聊的完全是两件事
        assertFalse(openingMatches("帮我规划周六的行程", "这个 bug 怎么复现"))
    }

    @Test
    fun `开头是前缀也算同一条`() {
        // 用户后来在第一句后面补了半句，仍然认得出是同一条
        assertTrue(openingMatches("帮我写个周报", "帮我写个周报，重点写这周的联调"))
    }

    @Test
    fun `换行与缩进差异不算不同`() {
        assertTrue(
            openingMatches(
                "第一行\n  第二行",
                "第一行 第二行",
            ),
        )
    }

    @Test
    fun `只比开头，不比全文`() {
        // 前 200 个字一样，之后分叉：探测只看前 120 个字，所以仍算同一条
        val head = "问".repeat(200)
        assertTrue(openingMatches(head + "甲".repeat(500), head + "乙".repeat(500)))
    }

    @Test
    fun `开头就分叉的两条不算同一条`() {
        val head = "问".repeat(100)
        assertFalse(openingMatches(head + "甲".repeat(50), head + "乙".repeat(50)))
    }

    @Test
    fun `长到超过探测长度时仍能认出同一条`() {
        val long = "问".repeat(SameConversationProbeChars * 3)
        assertTrue(openingMatches(long, long + "补充"))
    }

    @Test
    fun `一边没有正文时按同名处理`() {
        // 空会话没有用户消息：此时"同名"是唯一可用的证据，
        // 拒绝覆盖反而会让用户重复导入出一堆空会话
        assertTrue(openingMatches(null, "帮我写个周报"))
        assertTrue(openingMatches("帮我写个周报", null))
        assertTrue(openingMatches("   ", "帮我写个周报"))
    }

    @Test
    fun `两边都没有正文时也算同名`() {
        assertTrue(openingMatches(null, null))
    }
}
