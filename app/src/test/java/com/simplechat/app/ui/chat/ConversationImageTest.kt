package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 长图分享的内存上限：超过就放弃，不能拿整个进程赌一张图。 */
class ConversationImageTest {

    @Test
    fun `normal height is kept`() {
        assertEquals(1_000, ConversationImage.bitmapHeight(1_000))
    }

    @Test
    fun `tiny height is padded to a visible minimum`() {
        assertEquals(320, ConversationImage.bitmapHeight(10))
    }

    @Test
    fun `exact limit is allowed`() {
        assertEquals(ConversationImage.MaxBitmapHeight, ConversationImage.bitmapHeight(ConversationImage.MaxBitmapHeight))
    }

    @Test
    fun `oversized height is rejected before allocating a bitmap`() {
        assertNull(ConversationImage.bitmapHeight(ConversationImage.MaxBitmapHeight + 1))
    }
}
