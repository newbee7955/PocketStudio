package cn.suishen.workshop

import cn.suishen.workshop.motion.splitBrief
import org.json.JSONArray

data class ProposedActions(val steps: List<String>, val keptOriginal: Boolean)

object ActionDecomposition {
    private fun words(s: String) = s.filter(Char::isLetterOrDigit)

    private fun candidates(reply: String): List<String> {
        val first = reply.indexOf('[')
        val last = reply.lastIndexOf(']')
        if (first < 0 || last <= first) return emptyList()
        val raw = reply.substring(first, last + 1)
        val cleaned =
            raw.replace("\\r", " ")
                .replace("\\n", " ")
                .replace("\\\"", "\"")
                .replace(Regex(",\\s*]"), "]")
        for (value in listOf(raw, cleaned)) {
            val array = runCatching { JSONArray(value) }.getOrNull() ?: continue
            if (array.length() > 128) return emptyList()
            val result =
                (0 until array.length()).mapNotNull {
                    (array.opt(it) as? String)?.trim()?.takeIf { line -> line.length in 1..200 }
                }
            if (result.isNotEmpty()) return result
        }
        return emptyList()
    }

    fun review(brief: String, reply: String): ProposedActions {
        val proposed = candidates(reply)
        val rows = mutableListOf<String>()
        var cursor = 0
        var preserved = false
        for (clause in splitBrief(brief)) {
            val source = words(clause)
            var offset = 0
            var next = cursor
            val parts = mutableListOf<String>()
            for (i in cursor until proposed.size) {
                val part = words(proposed[i])
                if (part.isNotEmpty() && source.startsWith(part, offset)) {
                    parts += proposed[i]
                    offset += part.length
                    next = i + 1
                    if (offset == source.length) break
                } else if (parts.isNotEmpty()) break
            }
            if (parts.isNotEmpty() && offset == source.length) {
                rows += parts
                cursor = next
            } else {
                // The source is authoritative for actors, left/right, counts and original order.
                rows += clause
                preserved = true
            }
        }
        require(rows.size in 1..64 && rows.all { it.length <= 200 }) { "请分成较短的动作要求后重试" }
        return ProposedActions(rows, preserved || cursor != proposed.size)
    }
}
