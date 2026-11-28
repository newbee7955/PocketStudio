package cn.suishen.workshop.motion

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

private const val DEFAULT_BRIEF = "坐下，然后拿起杯子，再放下杯子，最后起身。"

internal data class Analysis(
    val source: String,
    val duration: Long,
    val events: List<Event>,
    val coverage: Coverage,
    val rows: List<Step>,
    val models: Map<String, String>,
    val sampleCount: Int,
    val decodedCount: Int,
)

internal data class MotionSession(
    val title: String = "桌边动作排练",
    val brief: String = DEFAULT_BRIEF,
    val labels: List<String> = splitBrief(DEFAULT_BRIEF),
    val source: String = "demo",
    val path: String? = null,
    val stage: String = "plan",
    val analysis: Analysis? = null,
    val recordId: String? = null,
    val createdAt: Long? = null,
    val selected: Int = 0,
    val linkedBrief: String? = null,
    val pendingPath: String? = null,
) {
    fun beginCapture(file: File): MotionSession = copy(pendingPath = file.absolutePath)

    fun abandonCapture(file: File, mediaDir: File): MotionSession {
        if (pendingPath != file.absolutePath) return this
        val pending = file.canonicalFile
        if (
            pending.parentFile == mediaDir.canonicalFile &&
                pending != path?.let { File(it).canonicalFile }
        )
            pending.delete()
        return copy(pendingPath = null)
    }

    fun acceptCapture(file: File): MotionSession =
        if (pendingPath == file.absolutePath) withTake(file, "camera") else this

    fun withTake(file: File, source: String): MotionSession =
        copy(
            source = source,
            path = file.absolutePath,
            pendingPath = null,
            analysis = null,
            stage = "source",
            selected = 0,
            recordId = null,
            createdAt = null,
        )

    fun identified(): MotionSession =
        if (recordId == null)
            copy(
                recordId = java.util.UUID.randomUUID().toString(),
                createdAt = System.currentTimeMillis(),
            )
        else this

    fun encode(privateDraft: Boolean): String =
        JSONObject()
            .apply {
                put("schemaVersion", 1)
                put("title", title)
                put("brief", brief)
                put("requirements", JSONArray(labels))
                put("source", source)
                put("stage", stage)
                put("selected", selected)
                if (privateDraft) {
                    put("pendingPath", pendingPath)
                    put("linkedBrief", linkedBrief)
                    put("mediaPath", path)
                    put("recordId", recordId)
                    put("createdAt", createdAt)
                }
                analysis?.let { a ->
                    put("durationMs", a.duration)
                    put("timeBase", "relative-to-video-start-ms")
                    put(
                        "method",
                        when {
                            a.source == "demo" -> "desk-animation-annotations-v1"
                            a.models.isEmpty() -> "manual-review"
                            else -> "mediapipe-tasks-vision-0.10.32 / single-person-desk-rules-v1"
                        },
                    )
                    put("sampleIntervalMs", if (a.models.isEmpty()) 0 else SAMPLE_MS)
                    put("samplesRequested", a.sampleCount)
                    put("samplesDecoded", a.decodedCount)
                    put("modelsSha256", JSONObject(a.models))
                    put(
                        "coverage",
                        JSONObject().put("pose", a.coverage.pose).put("cupAndHand", a.coverage.cup),
                    )
                    put(
                        "events",
                        JSONArray().apply {
                            a.events.forEach { e ->
                                put(
                                    JSONObject()
                                        .put("kind", e.kind.name)
                                        .put("startMs", e.lo)
                                        .put("endMs", e.hi)
                                        .put("evidence", e.evidence)
                                        .put("uncertain", e.uncertain)
                                )
                            }
                        },
                    )
                    put(
                        "steps",
                        JSONArray().apply {
                            a.rows.forEach { row ->
                                put(
                                    JSONObject()
                                        .put("label", row.label)
                                        .put("automatic", row.auto.json())
                                        .put("review", row.manual?.json())
                                )
                            }
                        },
                    )
                }
            }
            .toString()

    companion object {
        fun decode(text: String): MotionSession {
            val o = JSONObject(text)
            require(o.getInt("schemaVersion") == 1) { "无法读取该版本的排练记录" }
            val source = o.getString("source")
            val a =
                if (!o.has("durationMs")) null
                else {
                    val c = o.getJSONObject("coverage")
                    val models = o.getJSONObject("modelsSha256")
                    Analysis(
                        source,
                        o.getLong("durationMs"),
                        o.getJSONArray("events").objects().map {
                            Event(
                                Kind.valueOf(it.getString("kind")),
                                it.getLong("startMs"),
                                it.getLong("endMs"),
                                it.getString("evidence"),
                                it.getBoolean("uncertain"),
                            )
                        },
                        Coverage(c.getDouble("pose"), c.getDouble("cupAndHand")),
                        o.getJSONArray("steps").objects().map {
                            Step(
                                it.getString("label"),
                                it.getJSONObject("automatic").judgment(),
                                it.optJSONObject("review")?.judgment(),
                            )
                        },
                        models.keys().asSequence().associateWith { models.getString(it) },
                        o.getInt("samplesRequested"),
                        o.getInt("samplesDecoded"),
                    )
                }
            val labels = o.getJSONArray("requirements")
            return MotionSession(
                o.getString("title"),
                o.getString("brief"),
                List(labels.length()) { labels.getString(it) },
                source,
                o.nullString("mediaPath"),
                o.getString("stage"),
                a,
                o.nullString("recordId"),
                o.nullLong("createdAt"),
                o.optInt("selected", 0),
                o.nullString("linkedBrief"),
                o.nullString("pendingPath"),
            )
        }
    }
}

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

private fun JSONObject.nullLong(key: String): Long? = if (isNull(key)) null else getLong(key)

private fun JSONObject.nullString(key: String): String? = if (isNull(key)) null else getString(key)

private fun Judgment.json() =
    JSONObject()
        .put("status", status.name)
        .put("startMs", start ?: JSONObject.NULL)
        .put("endMs", end ?: JSONObject.NULL)
        .put("evidence", evidence)

private fun JSONObject.judgment() =
    Judgment(
        Status.valueOf(getString("status")),
        nullLong("startMs"),
        nullLong("endMs"),
        getString("evidence"),
    )

internal fun startSession(
    draft: MotionSession?,
    saved: MotionSession?,
    initialBrief: String?,
): MotionSession {
    if (saved != null) return draft ?: saved
    if (!initialBrief.isNullOrBlank() && draft?.linkedBrief != initialBrief)
        return MotionSession(
            brief = initialBrief,
            labels = splitBrief(initialBrief),
            title = "人物动作排练",
            linkedBrief = initialBrief,
        )
    return draft ?: MotionSession()
}
