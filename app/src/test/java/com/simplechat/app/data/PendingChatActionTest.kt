package com.simplechat.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** 通知动作排队：连点两次不能把第一条挤掉。 */
class PendingChatActionTest {

    @Test
    fun `two rapid actions are both delivered in order`() = runBlocking {
        val first = PendingChatAction.Action("c1", "第一条", continueGeneration = false)
        val second = PendingChatAction.Action("c1", null, continueGeneration = true)

        // Channel.UNLIMITED 会在订阅前就缓冲，所以先 post 再 collect 也保证 FIFO
        PendingChatAction.post(first)
        PendingChatAction.post(second)

        val received = mutableListOf<PendingChatAction.Action>()
        val collector = CoroutineScope(Dispatchers.Default).launch {
            PendingChatAction.pending.collect { received += it }
        }
        withTimeout(2_000) {
            while (received.size < 2) delay(10)
        }
        collector.cancel()

        assertEquals(listOf(first, second), received)
    }
}
