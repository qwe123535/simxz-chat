package com.simplechat.app.data

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * 从通知栏带进来的一次操作。
 *
 * 通知上的「回复」和「继续生成」都会先把 App 拉到前台，再把这个动作放进这里 ——
 * 因为真正发请求的是 `ChatViewModel` 里的协程，广播接收器跑完就结束了，
 * 它没法自己发起一轮流式请求。
 *
 * 用 Channel 而不是 StateFlow：早先是一个单槽，用户 quick 连点两次（或某些 ROM
 * 把广播投递了两遍），第二个动作会在 ViewModel 收集之前覆盖第一个，消息就丢了。
 * `Channel.UNLIMITED` 保证每个动作都排着队，冷启动放在 ViewModel 之前也不会丢 ——
 * receiveAsFlow 会一直等到消费者出现。
 */
object PendingChatAction {

    data class Action(
        val conversationId: String,
        /** 要发出去的文本；[continueGeneration] 为 true 时为 null。 */
        val text: String?,
        /** 续写最后一条回复，而不是发新消息。 */
        val continueGeneration: Boolean,
    )

    private val channel = Channel<Action>(Channel.UNLIMITED)

    val pending: Flow<Action> = channel.receiveAsFlow()

    fun post(action: Action) {
        channel.trySend(action)
    }

    /**
     * 取走一个动作。取走之后同一个动作不会再被执行第二次。
     *
     * 保留这个方法给"手动消费"的调用方（如启动链路里的兜底），
     * ViewModel 的 collector 直接收 [pending] 里的值，不必再手动 consume。
     */
    suspend fun consume(): Action? = channel.receiveCatching().getOrNull()
}
