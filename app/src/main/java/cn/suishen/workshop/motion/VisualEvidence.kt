package cn.suishen.workshop.motion

import org.json.JSONArray
import org.json.JSONObject

internal enum class Sight {
    YES,
    NO,
    UNSURE,
}

/** Only the decoder assigns source times. The model can refer to indexes in this list. */
internal data class SeenWindow(
    val frames: List<Long>,
    val sight: Sight,
    val detail: String,
    val first: Int? = null,
    val last: Int? = null,
) {
    fun occurrence(): LongRange? {
        if (
            sight != Sight.YES ||
                first == null ||
                last == null ||
                first !in frames.indices ||
                last !in frames.indices ||
                last <= first ||
                frames[last] <= frames[first]
        )
            return null
        return frames[first]..frames[last]
    }
}

internal data class VisualTrace(val engine: String, val windows: List<SeenWindow>)

internal fun visualWindows(duration: Long, closestUs: (Long) -> Long): List<List<Long>> {
    require(duration > 0)
    val span = minOf(3000L, duration - 1)
    val tail = duration - 1 - span
    val count = (1 + (tail + 2199L) / 2200L).coerceAtMost(16L).toInt()
    return List(count) { i ->
            val start = if (count == 1) 0L else tail * i / (count - 1)
            (0..12)
                .map { closestUs((start + span * it / 12) * 1000) }
                .filter { it >= 0 && it / 1000 < duration }
                .distinctBy { it / 1000 }
                .sorted()
        }
        .distinct()
}

private fun JSONObject.index(key: String): Int? =
    (opt(key) as? Number)?.let { if (it.toDouble() == it.toInt().toDouble()) it.toInt() else null }

/**
 * A handful of still images cannot prove a timed hold, exact repetitions, or an absence throughout.
 */
internal fun visualLimit(label: String): String? {
    val s = label.lowercase()
    if (
        Regex(
                """(?:全程|一直|始终|从头到尾|自始至终|\b(?:throughout|at all times|the entire (?:video|time)|the whole time)\b)"""
            )
            .containsMatchIn(s)
    )
        return "这一步要求整个过程持续满足条件，片段采样无法确认全程。"
    if (
        Regex(
                """(?:[0-9零一二两三四五六七八九十百半几多]+\s*(?:个)?(?:次|遍|下(?!巴|面|方)|圈|秒|分钟)|\b(?:twice|thrice|(?:\d+|one|two|three|four|five|ten|several)\s+(?:times?|seconds?|minutes?))\b)"""
            )
            .containsMatchIn(s)
    )
        return "这一步指定了次数或时长，采样画面不足以连续核实。"
    if (
        Regex("""(?:不要|不得|不许|不能|没有|不曾|始终不|一直不|全程不|从不|别(?=[挥拿举放走动转])|\b(?:never|without|not)\b)""")
            .containsMatchIn(s)
    )
        return "这一步要求确认某个动作没有发生，离散帧无法证明整段过程。"
    if (
        Regex(
                """(?:说出|说一[句遍]|喊出|喊一声|唱出|大声说|朗读|念出|发出声音|闭着眼睛想|\b(?:say aloud|shout|recite|sing aloud)\b)"""
            )
            .containsMatchIn(s)
    )
        return "这项要求涉及声音或内在状态，需要补充画面以外的依据。"
    return null
}

internal data class FrameDescription(val visible: Boolean, val description: String)

private fun responseArray(raw: String, key: String): JSONArray? {
    val text =
        raw.trim()
            .removePrefix("\u0060\u0060\u0060json")
            .removePrefix("\u0060\u0060\u0060")
            .removeSuffix("\u0060\u0060\u0060")
            .trim()
    return runCatching {
            if (text.startsWith("[")) JSONArray(text) else JSONObject(text).getJSONArray(key)
        }
        .getOrNull()
}

internal fun parseFrameDescriptions(raw: String, count: Int): List<FrameDescription>? {
    val array = responseArray(raw, "frames") ?: return null
    if (array.length() != count) return null
    val observations = mutableMapOf<Int, FrameDescription>()
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: return null
        val frame = obj.index("f") ?: return null
        val actor = obj.optString("actor")
        val caption = (obj.opt("description") as? String)?.trim()?.take(350).orEmpty()
        if (
            frame !in 0 until count ||
                frame in observations ||
                caption.isEmpty() ||
                actor !in setOf("visible", "unclear")
        )
            return null
        observations[frame] = FrameDescription(actor == "visible", caption)
    }
    return List(count) { observations.getValue(it) }
}

internal fun parseWindowResponse(
    raw: String,
    ids: List<String>,
    frames: List<Long>,
): Map<String, SeenWindow> {
    val array = responseArray(raw, "steps")
    val rows =
        (0 until (array?.length() ?: 0))
            .mapNotNull { array?.optJSONObject(it) }
            .groupBy { it.optString("id") }
    return ids.associateWith { id ->
        val row = rows[id]?.singleOrNull()
        val detail = (row?.opt("detail") as? String).orEmpty().trim().take(360)
        val first = row?.index("first")
        val last = row?.index("last")
        val sight =
            when {
                frames.size < 2 || detail.isEmpty() -> Sight.UNSURE
                row?.optString("verdict") == "done" &&
                    first != null &&
                    last != null &&
                    first in frames.indices &&
                    last in frames.indices &&
                    first < last &&
                    frames[first] < frames[last] -> Sight.YES
                row?.optString("verdict") == "not_seen" &&
                    row.has("first") &&
                    row.isNull("first") &&
                    row.has("last") &&
                    row.isNull("last") -> Sight.NO
                else -> Sight.UNSURE
            }
        SeenWindow(
            frames,
            sight,
            detail.ifEmpty { "模型没有返回可核对的画面依据。" },
            first.takeIf { sight == Sight.YES },
            last.takeIf { sight == Sight.YES },
        )
    }
}

private data class Match(val range: LongRange, val quote: String)

private fun matches(windows: List<SeenWindow>): List<Match> {
    val merged = mutableListOf<Match>()
    for (w in windows.sortedBy { it.frames.firstOrNull() }) {
        val range = w.occurrence() ?: continue
        val previous = merged.lastOrNull()
        if (previous != null && range.first <= previous.range.last) {
            merged[merged.lastIndex] =
                previous.copy(range = previous.range.first..maxOf(previous.range.last, range.last))
        } else merged.add(Match(range, w.detail))
    }
    return merged
}

private fun covered(windows: List<SeenWindow>, duration: Long): Boolean {
    if (windows.isEmpty() || windows.any { it.sight != Sight.NO }) return false
    val pts = windows.flatMap { it.frames }.distinct().sorted()
    return pts.size >= 3 &&
        pts.first() <= 1100 &&
        duration - pts.last() <= 1100 &&
        pts.zipWithNext().all { (a, b) -> b - a <= 1250 }
}

/**
 * Reconcile one set of windows per step. A negative has inspected frames but no occurrence time.
 */
internal fun judgeVisual(
    labels: List<String>,
    records: Map<Int, List<SeenWindow>>,
    duration: Long,
    engine: String,
    anchors: Map<Int, Judgment> = emptyMap(),
    identities: Map<Int, String> = emptyMap(),
    deskCandidates: Map<Int, List<Event>> = emptyMap(),
): Map<Int, Judgment> {
    val used = mutableMapOf<String, MutableList<LongRange>>()
    val result = linkedMapOf<Int, Judgment>()
    var previousStart = -1L
    for ((i, label) in labels.withIndex()) {
        val windows = records[i]
        val events = deskCandidates[i].orEmpty()
        if (windows == null && events.isEmpty()) {
            val anchor = anchors[i]
            if (anchor?.status in listOf(Status.DONE, Status.ORDER, Status.REPEATED))
                previousStart = maxOf(previousStart, anchor?.start ?: -1L)
            continue
        }
        val trace = windows?.let { VisualTrace(engine, it) }
        val consumed =
            used.getOrPut(identities[i] ?: label.filterNot(Char::isWhitespace).lowercase()) {
                mutableListOf()
            }
        val all =
            if (events.isEmpty()) matches(windows.orEmpty())
            else events.map { Match(it.lo..it.hi, it.evidence) }
        val available =
            all.filter { m ->
                consumed.none { it.first <= m.range.last && m.range.first <= it.last }
            }
        val hit =
            available.firstOrNull { it.range.first >= previousStart } ?: available.firstOrNull()
        result[i] =
            when {
                hit != null -> {
                    val inverted = hit.range.last < previousStart
                    consumed.add(hit.range)
                    previousStart = maxOf(previousStart, hit.range.first)
                    Judgment(
                        if (inverted) Status.ORDER else Status.DONE,
                        hit.range.first,
                        hit.range.last,
                        (if (inverted) "这个动作出现在前一步之前。" else "") + hit.quote,
                        trace,
                    )
                }
                all.isNotEmpty() ->
                    Judgment(Status.UNCERTAIN, null, null, "这段动作已对应前面的相同步骤，没有找到另一段独立的完成证据。", trace)
                covered(windows.orEmpty(), duration) ->
                    Judgment(
                        Status.MISSING,
                        null,
                        null,
                        "已检查的画面中未见这一步。" + windows.orEmpty().first().detail,
                        trace,
                    )
                else ->
                    Judgment(
                        Status.UNCERTAIN,
                        null,
                        null,
                        windows.orEmpty().firstOrNull { it.sight == Sight.UNSURE }?.detail
                            ?: "已检查的画面不足以判断整段录像是否完成这一步。",
                        trace,
                    )
            }
    }
    return result
}

internal fun VisualTrace.json(): JSONObject =
    JSONObject()
        .put("engine", engine)
        .put(
            "windows",
            JSONArray().also { a ->
                windows.forEach { w ->
                    a.put(
                        JSONObject()
                            .put("ptsMs", JSONArray(w.frames))
                            .put("sight", w.sight.name)
                            .put("detail", w.detail)
                            .put("first", w.first)
                            .put("last", w.last)
                    )
                }
            },
        )

internal fun readTrace(o: JSONObject?): VisualTrace? {
    val entries = o?.optJSONArray("windows") ?: return null
    return VisualTrace(
        o.getString("engine"),
        List(entries.length()) { i ->
            val w = entries.getJSONObject(i)
            val times = w.getJSONArray("ptsMs")
            SeenWindow(
                List(times.length()) { times.getLong(it) },
                Sight.valueOf(w.getString("sight")),
                w.getString("detail"),
                w.index("first"),
                w.index("last"),
            )
        },
    )
}
