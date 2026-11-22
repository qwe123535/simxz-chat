package com.simplechat.app.data.import

/**
 * Decode fields directly: no raw-message copy, JsonObject tree or second copy of one fragment.
 *
 * 时间线的构造交给 [DeepSeekHistory.ToolTimeline] —— 与 `parsedMessage(JsonObject)` 共用同一份规则。
 * 片段里的数组字段（`queries` / `results`）按**原文**切出来再交给它解析：
 * 这里不建 JsonObject 树，正是这个读取器存在的理由（见 `JsonStream` 的说明）。
 */
internal fun readDeepSeekMessage(stream: JsonStream): DeepSeekHistory.ParsedMessage {
    var id: Long? = null
    var parent: Long? = null
    var role: String? = null
    var status: String? = null
    var insertedAt: String? = null
    val request = TextParts()
    val response = TextParts()
    val template = TextParts()
    val thinks = mutableListOf<Pair<String, Long>>()
    val images = mutableListOf<String>()
    // 收口要等 inserted_at（思考块靠它算起止），而字段顺序不保证，所以先攒着最后再 build
    var timeline: DeepSeekHistory.ToolTimeline? = null
    stream.beginObject()
    while (stream.hasNextField()) {
        when (stream.fieldName()) {
            "id" -> id = stream.textValue()?.toLongOrNull()
            "parent_id" -> parent = stream.textValue()?.toLongOrNull()
            "role" -> role = stream.textValue()
            "status" -> status = stream.textValue()
            "inserted_at" -> insertedAt = stream.textValue()
            "fragments" -> {
                if (stream.valueKind() == 'n') { stream.skipValue(); continue }
                stream.beginArray()
                val tools = DeepSeekHistory.ToolTimeline()
                while (stream.hasNextArrayElement()) {
                    var type: String? = null
                    var content = ""
                    var elapsed = 0L
                    var queries: String? = null
                    var results: String? = null
                    var url: String? = null
                    var title: String? = null
                    var publishedAt: String? = null
                    var pattern: String? = null
                    var fragmentStatus: String? = null
                    var staged = false
                    val files = mutableListOf<String>()
                    stream.beginObject()
                    while (stream.hasNextField()) {
                        when (stream.fieldName()) {
                            "type" -> type = stream.textValue()
                            "content" -> content = stream.textValue().orEmpty()
                            "elapsed_secs" -> elapsed = stream.textValue()?.toLongOrNull() ?: 0L
                            // 数组字段整段切原文，交给 ToolTimeline 那边统一解析
                            "queries" -> queries = stream.captureValue()
                            "results" -> results = stream.captureValue()
                            "url" -> url = stream.textValue()
                            "title" -> title = stream.textValue()
                            "published_at" -> publishedAt = stream.textValue()
                            "pattern" -> pattern = stream.textValue()
                            "status" -> fragmentStatus = stream.textValue()
                            // 显式的 null 不算"有轮次编号"（见 DeepSeekHistory.hasValue）
                            "stage_id" -> staged = stream.textValue() != null
                            "files" -> {
                                if (stream.valueKind() == 'n') { stream.skipValue(); continue }
                                stream.beginArray()
                                while (stream.hasNextArrayElement()) {
                                    var image = false
                                    var path: String? = null
                                    stream.beginObject()
                                    while (stream.hasNextField()) {
                                        when (stream.fieldName()) {
                                            "is_image" -> image = stream.textValue() == "true"
                                            "export_path" -> path = stream.textValue()
                                            else -> stream.skipValue()
                                        }
                                    }
                                    if (image && path != null) files += path
                                }
                            }
                            else -> stream.skipValue()
                        }
                    }
                    val failed = fragmentStatus == "FAILED"
                    when (type) {
                        "REQUEST" -> request.add(content)
                        "RESPONSE" -> {
                            response.add(content)
                            tools.text(content)
                        }
                        "TEMPLATE_RESPONSE" -> {
                            template.add(content)
                            tools.text(content)
                        }
                        "THINK" -> {
                            thinks += content to elapsed
                            tools.thinking(content, elapsed)
                        }
                        "FILE" -> images += files
                        // ── 搜索 / 读链过程：进 timeline，正文不受影响 ──
                        "TOOL_SEARCH" -> tools.search(
                            queries = DeepSeekHistory.searchQueries(queries),
                            results = DeepSeekHistory.searchSources(results),
                            failed = failed,
                            staged = staged,
                        )
                        "TOOL_IMAGE_SEARCH" -> tools.imageSearch(
                            results = DeepSeekHistory.imageSources(results),
                            failed = failed,
                            staged = staged,
                        )
                        "TOOL_OPEN" -> tools.open(
                            url = url.orEmpty(),
                            title = title,
                            publishedAt = publishedAt,
                            failed = failed,
                            staged = staged,
                        )
                        "TOOL_FIND" -> tools.find(
                            url = url.orEmpty(),
                            pattern = pattern.orEmpty(),
                            staged = staged,
                        )
                        "READ_LINK" -> DeepSeekHistory.readLinks(results).forEach { (link, name) ->
                            tools.readLink(link, name)
                        }
                    }
                }
                timeline = tools
            }
            else -> stream.skipValue()
        }
    }
    return DeepSeekHistory.ParsedMessage(
        number = requireNotNull(id) { "Message has no supported numeric id" },
        parentNumber = parent, role = role, status = status, insertedAt = insertedAt,
        request = request.value(), response = response.value(), template = template.value(),
        thinks = thinks, imagePaths = images,
        timeline = timeline?.build(DeepSeekHistory.isoMillis(insertedAt) ?: 0L).orEmpty(),
    )
}

private class TextParts {
    private var first: String? = null
    private var joined: StringBuilder? = null
    fun add(text: String) {
        if (text.isEmpty()) return
        if (first == null) first = text
        else {
            val builder = joined ?: StringBuilder(first!!).also { joined = it }
            builder.append(text)
        }
    }
    fun value(): String = joined?.toString() ?: first.orEmpty()
}
