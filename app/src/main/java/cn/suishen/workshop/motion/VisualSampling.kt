package cn.suishen.workshop.motion

import kotlin.math.abs
import kotlin.math.sqrt

/** Small block signatures keep a moving hand or foot visible against a mostly static background. */
internal class Thumbnail(private val pixels: IntArray) {
    init {
        require(pixels.size == 32 * 32)
    }

    fun distance(other: Thumbnail): Double {
        val blocks = DoubleArray(64)
        for (y in 0 until 32) for (x in 0 until 32) {
            val a = pixels[y * 32 + x]
            val b = other.pixels[y * 32 + x]
            val r = ((a shr 16 and 255) - (b shr 16 and 255)).toDouble()
            val g = ((a shr 8 and 255) - (b shr 8 and 255)).toDouble()
            val blue = ((a and 255) - (b and 255)).toDouble()
            blocks[(y / 4) * 8 + x / 4] += (r * r + g * g + blue * blue) / 48
        }
        blocks.sort()
        return sqrt((52 until 64).sumOf { blocks[it] } / 12)
    }
}

/** Preserve the time bounds, then cover distinct appearances inside the window in source order. */
internal fun selectFrames(points: List<Pair<Long, Thumbnail>>): List<Long> {
    if (points.size <= 4) return points.map { it.first }
    val chosen = mutableListOf(0, points.lastIndex)
    val span = (points.last().first - points.first().first).coerceAtLeast(1)
    val distances = mutableMapOf<Pair<Int, Int>, Double>()
    while (chosen.size < 4) {
        val best =
            points.indices
                .filterNot { it in chosen }
                .maxBy { i ->
                    val t = points[i].first
                    val gap = chosen.minOf { abs(t - points[it].first) }.toDouble() / span
                    val difference =
                        chosen.minOf { j ->
                            distances.getOrPut(minOf(i, j) to maxOf(i, j)) {
                                points[i].second.distance(points[j].second)
                            }
                        }
                    (difference + 12.0) * sqrt(gap)
                }
        chosen.add(best)
    }
    return chosen.sorted().map { points[it].first }
}
