package com.alvimio.vision

/** How much the phone has to do. AUTO picks one from the phone's memory and changes it when the phone cannot keep up. */
enum class Tier(val label: String, val pages: Int, val samples: Int) {
    LITE("Lite", 1, 0), NORMAL("Normal", 3, 2), FULL("Full", 5, 4);

    companion object {
        fun forPhone(memBytes: Long) = if (memBytes < 4_600_000_000L) LITE else NORMAL
    }
}

/**
 * Keeps the picture smooth. Counts frames and answers with what to change.
 * No Android classes here, so it can be tested on a computer.
 */
class Pace {
    enum class Act { NONE, LESS_PIXELS, MORE_PIXELS, HALF_RATE, LITE }
    var level = 1
    /** The sharpest level that this phone could not hold; it is not tried again. */
    var floor = 0
    private var bad = 0
    private var good = 0

    /** Called about every 1.5 s. [target] is the wanted frame rate. */
    fun judge(fps: Int, target: Int, hot: Boolean, lite: Boolean): Act {
        if (fps < target * 0.82f || hot) {
            good = 0
            if (++bad < 2) return Act.NONE
            bad = 0
            if (target > 30) return Act.HALF_RATE
            if (level < LAST) { level++; if (!hot) floor = level; return Act.LESS_PIXELS }
            return if (!lite && !hot && fps < 22) Act.LITE else Act.NONE
        }
        bad = 0
        if (fps >= target * 0.93f && level > floor && ++good > 14) { good = 0; level--; return Act.MORE_PIXELS }
        return Act.NONE
    }

    companion object {
        const val LAST = 3
        /** Never fewer than 720 lines, because below that text cannot be read. */
        fun scale(level: Int, lines: Int): Float { val least = (720f / lines.coerceAtLeast(1)).coerceIn(0.4f, 1f); return 1f - (1f - least) * level / LAST }
    }
}
