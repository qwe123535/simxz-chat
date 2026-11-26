package com.simplechat.app.data

import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.db.PresetEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 备份专用的 Json 实例。
 *
 * 与网络层的 `ChatApi.defaultJson()` 刻意分开：
 * 网络层要"紧凑 + 未知字段容忍"，备份要"**缩进好读** + 默认值补齐"——
 * 导出的文件是给人看的，一行 JSON 没法读也没法 diff。
 */
internal val backupJson: Json = Json {
    prettyPrint = true
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * 备份文件格式。
 *
 * 刻意**扁平**：会话下面直接挂消息数组，而不是两张平行表。
 * 导出文件是给人看、给别的工具读的，嵌套结构比「外键 + 表连接」直观得多。
 * 导入时再把嵌套拆回两张表。
 *
 * 不带 `notification`/`UI` 之类的派生字段 —— 只存数据，不存状态。
 */
@Serializable
data class BackupFile(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val exportedAt: Long,
    val conversations: List<BackupConversation> = emptyList(),
    val presets: List<BackupPreset> = emptyList(),
) {
    companion object {
        const val FORMAT = "simplechat-backup"

        /**
         * v1：槽位模型（`slotIndex`）。
         * v2：**树**（`parentId`）—— 语义变了，老文件不再兼容。
         */
        const val VERSION = 2
    }
}

@Serializable
data class BackupConversation(
    val id: String,
    val title: String,
    /** CREATIVE | ROLEPLAY */
    val mode: String,
    val provider: String = "DEEPSEEK",
    val model: String = "",
    val systemPrompt: String? = null,
    val pinned: Boolean = false,
    val pinnedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** 挂载的预设 id，按拼接顺序。 */
    val enabledPresetIds: List<String> = emptyList(),
    val messages: List<BackupMessage> = emptyList(),
    /**
     * 上下文压缩摘要。
     *
     * 摘要只改变「发给模型的历史」：本地消息一条不少，所以它和消息一样是会话状态。
     * 以前备份不带这一列，恢复后压缩就没了，用户以为还在压缩、实际每次都发全量 ——
     * token 用量翻倍还看不出原因。旧备份没有这个字段，读进来是空列表；
     * 老版本 App 读到新备份会忽略它（`ignoreUnknownKeys = true`），不用升版本号。
     */
    val compactions: List<BackupCompaction> = emptyList(),
)

@Serializable
data class BackupMessage(
    val id: String,
    /** 父亲消息 id；空串为根。 */
    val parentId: String = "",
    val variantIndex: Int = 0,
    val active: Boolean = true,
    /** user | assistant */
    val role: String,
    val content: String,
    /**
     * 附件（图片 / 纯文本文件）。
     *
     * 直接复用 [Attachment]：它是 `@Serializable` 的，而备份与数据库里存的是
     * 同一个东西 —— 再定义一套"备份专用"的镜像类，只会多一处要同步的字段。
     *
     * 旧版本的备份没有这个字段，读进来是空列表；新备份被旧版本读到也只是忽略
     * （`ignoreUnknownKeys = true`），所以**不需要**升版本号。
     */
    val attachments: List<Attachment> = emptyList(),
    val reasoning: String? = null,
    val status: String = "DONE",
    val errorMessage: String? = null,
    /** 这条由哪个模型产生；用户消息与老备份为 null。 */
    val model: String? = null,
    val thinkingMs: Long? = null,
    val ttftMs: Long? = null,
    val tps: Float? = null,
    /**
     * 内容块时间线（扩展通道：思考 / 搜索 / 引用 / 网页）。
     *
     * 与附件同一个道理：**备份里丢了它，搜索过程与引用角标就永久没了** ——
     * 正文还在，但它凭什么这么说、看了哪几个网页全没了。
     * 旧版本读到这一列会忽略（`ignoreUnknownKeys = true`），不需要升版本号。
     */
    val timeline: List<com.simplechat.app.net.ReplyBlock> = emptyList(),
    /** 结束原因（`end_turn` / `max_tokens` / `refusal` 等）。 */
    val stopReason: String? = null,
    val createdAt: Long,
)

/**
 * 一条压缩摘要的备份表示。
 *
 * `throughMessageId` 指向**备份里真实导出**的那条消息：导入时拿它核对边界还在不在，
 * 边界没落地（被回收站挡住 / 换 id 没同步）的摘要宁可丢掉，也不能挂上一条永远不生效的记录。
 */
@Serializable
data class BackupCompaction(
    val id: String,
    val throughMessageId: String,
    val summary: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class BackupPreset(
    val id: String,
    val name: String,
    val content: String,
    val sortOrder: Int = 0,
    val createdAt: Long,
    val updatedAt: Long = 0L,
)

// ── 实体 ↔ 备份模型 ──────────────────────────────────────

internal fun ConversationEntity.toBackup(
    messages: List<MessageEntity>,
    presetIds: List<String>,
    compactions: List<CompactionEntity> = emptyList(),
): BackupConversation = BackupConversation(
    id = id,
    title = title,
    mode = mode,
    provider = provider,
    model = model,
    systemPrompt = systemPrompt,
    pinned = pinned,
    pinnedAt = pinnedAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
    enabledPresetIds = presetIds,
    messages = messages.map { it.toBackup() },
    compactions = compactions.map { it.toBackup() },
)

internal fun CompactionEntity.toBackup(): BackupCompaction = BackupCompaction(
    id = id,
    throughMessageId = throughMessageId,
    summary = summary,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun BackupCompaction.toEntity(conversationId: String): CompactionEntity = CompactionEntity(
    id = id,
    conversationId = conversationId,
    throughMessageId = throughMessageId,
    summary = summary,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

/** 摘要上限：与生成侧的截断阈值保持一致，挡住手工改坏的备份把内存撑爆。 */
internal const val MaxCompactionSummaryChars = 262_144

/**
 * 只留下真能生效的摘要：正文非空、不超上限，且边界消息确实落了地。
 *
 * 抽成纯函数是为了钉死「导入了一条永远不生效的摘要」这条退化路径：
 * 界面上看不到压缩，请求也不会变短，用户还以为备份恢复了。
 */
internal fun List<BackupCompaction>.restorable(messageIds: Set<String>): List<BackupCompaction> =
    filter {
        it.summary.isNotBlank() &&
            it.summary.length <= MaxCompactionSummaryChars &&
            it.throughMessageId in messageIds
    }

internal fun PresetEntity.toBackup(): BackupPreset = BackupPreset(
    id = id,
    name = name,
    content = content,
    sortOrder = sortOrder,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun MessageEntity.toBackup(): BackupMessage = BackupMessage(
    id = id,
    parentId = parentId,
    variantIndex = variantIndex,
    active = active,
    role = role,
    content = content,
    attachments = Attachments.decode(attachments),
    reasoning = reasoning,
    status = status,
    errorMessage = errorMessage,
    model = model,
    thinkingMs = thinkingMs,
    ttftMs = ttftMs,
    tps = tps,
    timeline = com.simplechat.app.net.ReplyBlocks.decode(timeline),
    stopReason = stopReason,
    createdAt = createdAt,
)

internal fun BackupMessage.toEntity(conversationId: String): MessageEntity = MessageEntity(
    id = id,
    conversationId = conversationId,
    parentId = parentId,
    variantIndex = variantIndex,
    active = active,
    role = role,
    content = content,
    attachments = Attachments.encode(attachments),
    reasoning = reasoning,
    status = status,
    errorMessage = errorMessage,
    model = model,
    thinkingMs = thinkingMs,
    ttftMs = ttftMs,
    tps = tps,
    timeline = com.simplechat.app.net.ReplyBlocks.encode(timeline),
    stopReason = stopReason,
    createdAt = createdAt,
)

/**
 * 导入策略。
 *
 * 三种**都只影响会话**：预设一律按 id 覆盖，从不清理 —— 那是用户长期积累的资产，
 * 不该因为恢复一份备份就被删掉。
 */
enum class ImportMode {
    /** 增量：本机已有这个会话（按 id 判定）就跳过，只补新数据。多设备汇总用。 */
    MERGE,

    /**
     * 覆盖同名：本机有**同名**会话时，先删掉它再导入这一份。
     *
     * 判同名看标题而不是 id：同一条会话换台设备、或隔一次导出，id 就变了，
     * 而标题才是用户认得出的"同一个对话"。
     *
     * ⚠️ **标题会撞。** 两个人各写一个「周末计划」是完全正常的，标题一样、内容无关。
     * 早先只看标题，于是导入一份备份会把本机那条不相干的对话删掉，而且没有任何提示。
     * 现在还要核对**首条提问的开头**（[openingMatches]）：同名且开头相同才算同一条；
     * 同名但内容不同的，本机那条留着，导入的这条作为新会话落库。
     */
    REPLACE_SAME,

    /** 同名新命名：本机已有同名会话时，导入的这条改名「…（副本 N）」并换新 id，两条并存。 */
    RENAME,
}

/**
 * 判断"同名"的两条会话是不是**同一条**时，比对开头多少个字符。
 *
 * 120 个字足够区分"两个人都叫《周末计划》"这种撞名，又不至于因为
 * 用户后来编辑了第一句话的结尾而认不出来 —— 导入只比**前缀**，不比全文。
 */
internal const val SameConversationProbeChars = 120

/**
 * 两条会话的**首条提问**看起来是不是同一句（前缀比对，纯函数，有单测）。
 *
 * ### 为什么标题不够
 *
 * 「覆盖同名」原本只看标题。标题是用户随手起的，两个人各写一个「周末计划」
 * 就会撞 —— 于是导入一次备份，本机那条不相干的对话被删掉，界面上只表现为
 * "会话少了一条"，没有任何报错。这是 `TODO.md` 里记着的已知问题。
 *
 * 第一句话是**内容**，不是标签：撞名的两条会话几乎不可能用同一句话开头。
 * 所以用"标题相同 **且** 开头相同"当身份，比单看标题稳得多。
 *
 * 任一边拿不到正文时返回 `true`（按同名处理）：那说明这条会话还没有用户消息，
 * 或者来源格式给不出正文 —— 此时"同名"仍是唯一可用的证据，
 * 拒绝覆盖反而会让用户重复导入出一堆空会话。
 */
internal fun openingMatches(incoming: String?, existing: String?): Boolean {
    val a = normalizeOpening(incoming)
    val b = normalizeOpening(existing)
    if (a.isEmpty() || b.isEmpty()) return true
    val n = minOf(a.length, b.length, SameConversationProbeChars)
    return a.regionMatches(0, b, 0, n)
}

/** 折叠空白再取前 [SameConversationProbeChars] 个字：换行/缩进差异不该算成"不同的两句话"。 */
private fun normalizeOpening(text: String?): String {
    if (text.isNullOrBlank()) return ""
    val folded = StringBuilder(SameConversationProbeChars)
    var pendingSpace = false
    for (char in text) {
        if (char.isWhitespace()) {
            pendingSpace = folded.isNotEmpty()
            continue
        }
        if (pendingSpace) {
            folded.append(' ')
            pendingSpace = false
        }
        folded.append(char)
        if (folded.length >= SameConversationProbeChars) break
    }
    return folded.toString().trim()
}

/**
 * 给导入 / 分叉出来的会话起一个不撞名的副本标题。纯函数，有单测。
 *
 * 顺序：原名 → 原名（副本）→ 原名（副本 2）→ …
 * 后缀文案由调用方给（[suffix] / [suffixN]），因为它要随界面语言变。
 */
internal fun uniqueCopyTitle(
    title: String,
    taken: Set<String>,
    suffix: String,
    suffixN: (Int) -> String,
): String {
    if (title !in taken) return title
    val first = title + suffix
    if (first !in taken) return first
    var n = 2
    while (title + suffixN(n) in taken) n++
    return title + suffixN(n)
}

/**
 * 换掉会话与**全部消息**的 id，父子引用同步重映射。
 *
 * 同名副本必须换 id：不换的话 `upsert` 会把原会话覆盖掉 —— 那正好变成"覆盖同名"，
 * 而用户选的是"两条都留着"。消息同理，主键是全局的。
 */
internal fun BackupConversation.withFreshIds(newId: String): BackupConversation {
    fun remap(old: String): String = if (old.isBlank()) "" else "$newId#$old"
    return copy(
        id = newId,
        messages = messages.map { it.copy(id = remap(it.id), parentId = remap(it.parentId)) },
        // 摘要主键和边界消息一起换：否则同一个 id 再导入一次会 upsert 到原会话上，
        // 把别人的摘要搬走；边界指向的还是旧消息，摘要也永远不生效。
        compactions = compactions.map {
            it.copy(id = remap(it.id), throughMessageId = remap(it.throughMessageId))
        },
    )
}

/** 导入结果见 [ImportReport]（对账模型：声明数 / 导入数 / 失败原因）。 */
