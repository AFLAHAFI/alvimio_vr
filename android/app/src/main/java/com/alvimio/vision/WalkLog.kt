package com.alvimio.vision

/** A short diary of the tracking: when the place was lost, corrected or refused. Numbers only, no pictures. */
class WalkLog {
    private class Line(val t: Long, val s: String, val event: Boolean)
    private val l = ArrayDeque<Line>()
    private var next = 0L
    private var first = 0L

    @Synchronized fun add(t: Long, s: String) { put(Line(t, s, true)) }
    private fun put(x: Line) { if (first == 0L) first = x.t; l.addLast(x); while (l.size > 900) l.removeFirst() }
    /** Writes a line about every second. */
    @Synchronized fun tick(t: Long, s: () -> String) { if (t < next) return; next = t + 1_000_000_000L; put(Line(t, s(), false)) }

    /** The newest [n] lines. Events are always kept, the usual lines in between are thinned out. */
    @Synchronized fun text(n: Int): String {
        val ev = l.filter { it.event }.takeLast(n * 2 / 3); val from = if (ev.size == n * 2 / 3) ev.first().t else 0L
        val rest = l.filter { !it.event && it.t >= from }; val room = maxOf(1, n - ev.size); val step = maxOf(1, (rest.size + room - 1) / room)
        return (ev + rest.filterIndexed { i, _ -> i % step == 0 }).sortedBy { it.t }.joinToString("\n") { "%6.1f s  %s".format((it.t - first) / 1e9, it.s) }
    }
    @Synchronized fun all() = l.joinToString("\n") { "%6.1f s  %s".format((it.t - first) / 1e9, it.s) }
}
