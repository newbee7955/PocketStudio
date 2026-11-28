package cn.suishen.workshop.motion

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

internal enum class Kind {
    SIT,
    PICK,
    PLACE,
    RISE,
    OTHER,
}

internal enum class Status(val label: String) {
    DONE("已完成"),
    UNCERTAIN("待核对"),
    MISSING("未见此步"),
    ORDER("顺序有误"),
    REPEATED("动作重复"),
    UNSUPPORTED("需人工识别"),
}

internal data class Event(
    val kind: Kind,
    val lo: Long,
    val hi: Long,
    val evidence: String,
    val uncertain: Boolean = false,
)

internal data class Judgment(
    val status: Status,
    val start: Long?,
    val end: Long?,
    val evidence: String,
)

internal data class Step(val label: String, val auto: Judgment, val manual: Judgment? = null) {
    fun reviewed(status: Status, start: Long?, end: Long?, duration: Long): Step {
        require(
            (start == null && end == null) ||
                (start != null && end != null && start >= 0 && end > start && end <= duration)
        )
        return copy(manual = Judgment(status, start, end, "人工回看"))
    }
}

internal data class Pt(val x: Double, val y: Double)

internal data class Signal(
    val t: Long,
    val knee: Double?,
    val hipY: Double?,
    val cup: Pt?,
    val hands: List<Pt>,
)

internal data class Coverage(val pose: Double, val cup: Double)

internal fun splitBrief(text: String): List<String> =
    text
        .split(
            Regex(
                """[，,、。；;！!？?\n]+|然后|接下来|接着|随后|最后|之后|并且|并(?=拿|放|起|站|坐|伸|举|看|转|走|把|将|喝)|再(?=[\u3400-\u9FFF])|后(?=起身|站起|坐下|拿|放)"""
            )
        )
        .map { it.trim().replace(Regex("""^(?:首先|先|请|[0-9]+[.、）)])\s*"""), "").trim() }
        .filter { it.isNotEmpty() }

internal fun kindOf(label: String): Kind {
    val s = label.replace(" ", "")
    if (Regex("不要|别|不许|禁止|没有|不拿|不放|不坐|不起").containsMatchIn(s)) return Kind.OTHER
    return when {
        "杯" in s && Regex("放|搁").containsMatchIn(s) -> Kind.PLACE
        "杯" in s && Regex("拿|端起|举起|拾起|抓起").containsMatchIn(s) -> Kind.PICK
        Regex("坐下|坐到|落座|入座").containsMatchIn(s) -> Kind.SIT
        Regex("站起|起身|起立|站起来").containsMatchIn(s) -> Kind.RISE
        else -> Kind.OTHER
    }
}

internal fun demoEvents() =
    listOf(
        Event(Kind.SIT, 550, 2700, "示例标注：演员屈膝，落座到椅面。"),
        Event(Kind.PICK, 3050, 5600, "示例标注：演员的手移向杯子，杯子离开桌面。"),
        Event(Kind.PLACE, 6520, 8500, "示例标注：杯子下移，前景挡住了手与桌面的接触。", true),
        Event(Kind.RISE, 9350, 11700, "示例标注：演员伸膝，从椅前站起。"),
    )

internal fun align(
    labels: List<String>,
    events: List<Event>,
    duration: Long,
    coverage: Coverage,
): List<Step> {
    val kinds = labels.map(::kindOf)
    val groups = events.filter { it.lo < duration }.sortedBy { it.lo }.groupBy { it.kind }
    val used = mutableMapOf<Kind, Int>()
    val matched =
        kinds.map { kind ->
            val index = used.getOrDefault(kind, 0)
            used[kind] = index + 1
            groups[kind]?.getOrNull(index)
        }
    return labels.mapIndexed { index, label ->
        val kind = kinds[index]
        val event = matched[index]
        val visible = if (kind == Kind.SIT || kind == Kind.RISE) coverage.pose else coverage.cup
        val judgment =
            when {
                kind == Kind.OTHER ->
                    Judgment(Status.UNSUPPORTED, null, null, "该要求尚无对应动作规则，请回看并标注。")
                event == null && visible < .70 ->
                    Judgment(
                        Status.UNCERTAIN,
                        null,
                        null,
                        "可观测采样占比 ${(visible*100).toInt()}%，关键部位、手或杯子可能被遮挡或未入镜。",
                    )
                event == null -> Judgment(Status.MISSING, null, null, "可见时间内没有找到该动作所需的完整连续变化。")
                else -> {
                    val inverted =
                        matched.withIndex().any { (j, e) ->
                            e != null &&
                                ((j < index && e.lo > event.lo) || (j > index && e.lo < event.lo))
                        }
                    val extra = groups.getValue(kind).size > kinds.count { it == kind }
                    val (status, detail) =
                        when {
                            event.hi > duration -> Status.UNCERTAIN to "录像在动作结束前截断。"
                            event.uncertain -> Status.UNCERTAIN to ""
                            inverted -> Status.ORDER to "录像动作发生的顺序与清单不一致。"
                            extra ->
                                Status.REPEATED to "可见同类动作共 ${groups.getValue(kind).size} 次，超出清单数量。"
                            else -> Status.DONE to ""
                        }
                    Judgment(status, event.lo, minOf(duration, event.hi), event.evidence + detail)
                }
            }
        Step(label, judgment)
    }
}

internal const val SAMPLE_MS = 350L

private fun number(n: Double) = String.format(Locale.ROOT, "%.2f", n)

internal fun infer(frames: List<Signal>): List<Event> =
    (inferPose(frames) + inferCup(frames)).sortedBy { it.lo }

// A change needs two consecutive observations of the new posture and agreement
// between knee extension and the direction of vertical hip travel in the shot.
private fun inferPose(frames: List<Signal>): List<Event> {
    val events = mutableListOf<Event>()
    var baseline: Signal? = null
    var bend: Boolean? = null
    var candidate: Signal? = null
    var lastVisible = -10000L
    for (f in frames) {
        val knee = f.knee ?: continue
        val y = f.hipY ?: continue
        if (f.t - lastVisible > SAMPLE_MS * 2) {
            baseline = null
            bend = null
            candidate = null
        }
        lastVisible = f.t
        val current =
            when {
                knee <= 118 -> true
                knee >= 151 -> false
                else -> {
                    candidate = null
                    continue
                }
            }
        if (current == bend) {
            baseline = f
            candidate = null
            continue
        }
        val pending = candidate
        if (
            pending == null || (pending.knee!! <= 118) != current || f.t - pending.t > SAMPLE_MS * 2
        ) {
            candidate = f
            continue
        }
        val prior = baseline
        if (prior != null && f.t - prior.t <= 4000) {
            val dy = y - prior.hipY!!
            if ((current && dy > .045) || (!current && dy < -.045)) {
                events +=
                    Event(
                        if (current) Kind.SIT else Kind.RISE,
                        prior.t,
                        f.t,
                        "膝角 ${prior.knee!!.toInt()}° → ${knee.toInt()}°，髋部纵坐标 ${number(prior.hipY)} → ${number(y)}（归一化）。",
                    )
            }
        }
        baseline = f
        bend = current
        candidate = null
    }
    return events
}

// The detector reports a single cup or no measurement. Break a track when the
// cup jumps or disappears. Each direction can also be filmed independently.
private fun inferCup(frames: List<Signal>): List<Event> {
    val events = mutableListOf<Event>()
    val track = mutableListOf<Signal>()
    fun finish() {
        if (track.isNotEmpty()) events += cupTrack(track)
        track.clear()
    }
    for (frame in frames) {
        val cup = frame.cup ?: continue
        if (frame.hands.isEmpty()) continue
        val prev = track.lastOrNull()
        if (
            prev != null &&
                (frame.t - prev.t > SAMPLE_MS * 2 ||
                    hypot(prev.cup!!.x - cup.x, prev.cup.y - cup.y) > .25)
        )
            finish()
        track += frame
    }
    finish()
    return events
}

private fun cupTrack(track: List<Signal>): List<Event> {
    val events = mutableListOf<Event>()
    var rest: Signal? = null
    var contact: Signal? = null
    var peak: Signal? = null
    var descending: Signal? = null
    var lifted = false
    var prev: Signal? = null
    for (f in track) {
        val cup = f.cup!!
        val stable = prev?.cup?.let { hypot(it.x - cup.x, it.y - cup.y) < .035 } == true
        val near = f.hands.any { hypot(it.x - cup.x, it.y - cup.y) < .14 }
        if (near) {
            if (contact == null) contact = f
            val base = rest
            if (
                !lifted &&
                    base != null &&
                    f.t > contact.t &&
                    f.t - base.t <= 3500 &&
                    base.cup!!.y - cup.y > .075 &&
                    abs(base.cup.x - cup.x) < .30
            ) {
                events +=
                    Event(
                        Kind.PICK,
                        contact.t,
                        f.t,
                        "手靠近杯子，杯中心纵坐标由 ${number(base.cup.y)} 上移至 ${number(cup.y)}。",
                    )
                lifted = true
            }
            val top = peak
            if (top == null || cup.y <= top.cup!!.y + .012) {
                peak = f
                descending = null
            } else if (cup.y - top.cup.y > .075 && f.t - top.t <= 4000) {
                descending = f
            }
        } else {
            contact = null
            val top = peak
            val down = descending
            if (stable && top != null && down != null && f.t - down.t <= SAMPLE_MS * 2) {
                events +=
                    Event(
                        Kind.PLACE,
                        top.t,
                        f.t,
                        "手与杯子一起下移，杯中心纵坐标由 ${number(top.cup!!.y)} 降至 ${number(cup.y)}，杯停稳后手移开。",
                    )
            }
            if (stable) {
                rest = f
                lifted = false
            }
            peak = null
            descending = null
        }
        prev = f
    }
    val top = peak
    val down = descending
    if (top != null && down != null) {
        events += Event(Kind.PLACE, top.t, down.t, "手和杯子已下移，后续缺少杯停稳并与手分开的连续画面。", true)
    }
    return events
}
