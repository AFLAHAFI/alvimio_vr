package com.alvimio.vision

import android.graphics.Canvas
import android.graphics.Path
import androidx.core.graphics.PathParser

/** ALVIMIO's own icons, drawn as lines on a field of 24 x 24. A name that starts with "@" in a button means one of these. */
object Icons {
    // "F" in front: filled instead of a line
    private val src = mapOf(
        "close" to "M6 6L18 18M18 6L6 18",
        "min" to "M5.5 12H18.5",
        "more" to "FM5 10.2a1.8 1.8 0 1 0 0.01 0zM12 10.2a1.8 1.8 0 1 0 0.01 0zM19 10.2a1.8 1.8 0 1 0 0.01 0z",
        "back" to "M20 12H5M11 5.5L4.5 12L11 18.5",
        "reload" to "M19 12a7 7 0 1 1 -2.3 -5.2M19.5 3.5V8.2H14.8",
        "home" to "M4 11.5L12 4.5L20 11.5M6 10V19.5H10V14.5H14V19.5H18V10",
        "keys" to "M5 6.5H19a2 2 0 0 1 2 2V15.5a2 2 0 0 1 -2 2H5a2 2 0 0 1 -2 -2V8.5a2 2 0 0 1 2 -2zM7 10.2H7.1M12 10.2H12.1M17 10.2H17.1M8 14H16",
        "plus" to "M12 5V19M5 12H19",
        "grid" to "FM4 4h4v4h-4zM10 4h4v4h-4zM16 4h4v4h-4zM4 10h4v4h-4zM10 10h4v4h-4zM16 10h4v4h-4zM4 16h4v4h-4zM10 16h4v4h-4zM16 16h4v4h-4z",
        "search" to "M10.5 4.5a6 6 0 1 0 0.01 0zM15 15L20 20",
        "globe" to "M12 3.5a8.5 8.5 0 1 0 0.01 0zM3.5 12H20.5M12 3.5C8 7.5 8 16.5 12 20.5C16 16.5 16 7.5 12 3.5",
        "play" to "FM8 5.2C8 4.3 9 3.8 9.8 4.3L19.6 10.9C20.3 11.4 20.3 12.6 19.6 13.1L9.8 19.7C9 20.2 8 19.7 8 18.8z",
        "laptop" to "M6 5H18a1 1 0 0 1 1 1V15H5V6a1 1 0 0 1 1 -1zM2.5 18.5H21.5",
        "phone" to "M8.5 3H15.5a2 2 0 0 1 2 2V19a2 2 0 0 1 -2 2H8.5a2 2 0 0 1 -2 -2V5a2 2 0 0 1 2 -2zM11 18H13",
        "turned" to "M5 6.5H19a2 2 0 0 1 2 2V15.5a2 2 0 0 1 -2 2H5a2 2 0 0 1 -2 -2V8.5a2 2 0 0 1 2 -2zM18 11V13",
        "cube" to "M12 3.2L19.8 7.6V16.4L12 20.8L4.2 16.4V7.6zM4.2 7.6L12 12L19.8 7.6M12 12V20.8",
        "balloon" to "M12 3C8.3 3 6 5.8 6 9.2C6 12.8 9 15.8 12 15.8C15 15.8 18 12.8 18 9.2C18 5.8 15.7 3 12 3zM10.8 17.6L12 15.8L13.2 17.6zM12 17.6C12 19.2 13.6 19.4 12.6 21.4M9 8.6C9 7.3 9.9 6.3 11.2 6.1",
        "gear" to "M12 8.8a3.2 3.2 0 1 0 0.01 0zM12 3V5.6M12 18.4V21M3 12H5.6M18.4 12H21M5.6 5.6L7.5 7.5M16.5 16.5L18.4 18.4M18.4 5.6L16.5 7.5M7.5 16.5L5.6 18.4",
        "aim" to "M12 5.5a6.5 6.5 0 1 0 0.01 0zM12 2.5V7M12 17V21.5M2.5 12H7M17 12H21.5",
        "room" to "M4 5.5L12 3L20 5.5V18.5L12 21L4 18.5zM12 3V13.5M12 13.5L4 18.5M12 13.5L20 18.5",
        "moon" to "M19.5 14.2A8 8 0 1 1 9.8 4.5A6.6 6.6 0 0 0 19.5 14.2z",
        "star" to "M12 3.5L14.4 9.2L20.5 9.8L15.9 13.8L17.3 19.8L12 16.6L6.7 19.8L8.1 13.8L3.5 9.8L9.6 9.2z",
        "seat" to "M7 4.5V13H15.5M7 13L8 16.5H17.5L18.5 20.5M8 16.5L6.5 20.5M15.5 13a2 2 0 0 1 2 2V16.5",
        "vr" to "M5 7H19a2 2 0 0 1 2 2V15a2 2 0 0 1 -2 2H16.2L13.6 14.2C12.7 13.3 11.3 13.3 10.4 14.2L7.8 17H5a2 2 0 0 1 -2 -2V9a2 2 0 0 1 2 -2z",
        "camera" to "M5 7.5H8L9.5 5H14.5L16 7.5H19a2 2 0 0 1 2 2V17a2 2 0 0 1 -2 2H5a2 2 0 0 1 -2 -2V9.5a2 2 0 0 1 2 -2zM12 9.5a3.4 3.4 0 1 0 0.01 0z",
        "arrange" to "M3.5 7.5H8.5V16.5H3.5zM10.5 5.5H20.5V11H10.5zM10.5 13H20.5V18.5H10.5z",
        "hand" to "M7.5 12.5V6.8a1.4 1.4 0 0 1 2.8 0V11M10.3 11V4.6a1.4 1.4 0 0 1 2.8 0V11M13.1 11V5.6a1.4 1.4 0 0 1 2.8 0V12M15.9 12V8.4a1.4 1.4 0 0 1 2.8 0V14.5C18.7 18.4 16.4 21 12.9 21C9.9 21 8.4 19.8 6.9 17.2L4.6 13.4C3.9 12.1 5.4 11 6.5 12L7.5 13",
        "bolt" to "M13 3L5.5 13.5H11.5L10.5 21L18.5 10H12.5z",
        "doc" to "M7 3.5H14L18.5 8V20.5H7zM14 3.5V8H18.5M10 12.5H15.5M10 16H15.5",
        "down" to "M12 4V15M7 10.5L12 15.5L17 10.5M5 19.5H19",
        "help" to "M12 3.5a8.5 8.5 0 1 0 0.01 0zM9.4 9.6C9.4 6.6 14.6 6.6 14.6 9.6C14.6 11.6 12 11.6 12 13.6M12 16.6V16.7",
        "bin" to "M4.5 6.5H19.5M9 6.5V4H15V6.5M6.5 6.5L7.5 20H16.5L17.5 6.5M10.3 10V16.5M13.7 10V16.5",
        "power" to "M12 3.5V11.5M7 6.5a7.6 7.6 0 1 0 10 0",
        "wifi" to "M3.5 9.5C8.3 5 15.7 5 20.5 9.5M6.6 13C9.6 10.2 14.4 10.2 17.4 13M9.7 16.4C11 15.2 13 15.2 14.3 16.4M12 19.2V19.3",
        "big" to "M13.5 4.5H19.5V10.5M19.5 4.5L13 11M10.5 19.5H4.5V13.5M4.5 19.5L11 13",
        "small" to "M19.5 10H14V4.5M14 10L20 4M4.5 14H10V19.5M10 14L4 20",
        "textup" to "M3 18.5L8.5 5.5L14 18.5M5 14H12M18 7.5V13.5M15 10.5H21",
        "textdown" to "M3 18.5L8.5 5.5L14 18.5M5 14H12M15 10.5H21",
        "mic" to "M12 3.5a2.8 2.8 0 0 1 2.8 2.8V11.2a2.8 2.8 0 0 1 -5.6 0V6.3a2.8 2.8 0 0 1 2.8 -2.8zM6 11a6 6 0 0 0 12 0M12 17V20.5",
        "shift" to "M12 4.5L4.5 12H8.5V18.5H15.5V12H19.5z",
        "caps" to "M12 3L4.5 10.5H8.5V15.5H15.5V10.5H19.5zM8.5 19.5H15.5",
        "erase" to "M8.5 5.5H20a1 1 0 0 1 1 1V17.5a1 1 0 0 1 -1 1H8.5L3 12zM11.5 9.5L16.5 14.5M16.5 9.5L11.5 14.5",
        "enter" to "M19.5 5.5V13H5.5M10 8.5L5.5 13L10 17.5",
        "undo" to "M8.5 5L4.5 9L8.5 13M4.5 9H14a5.2 5.2 0 0 1 0 10.4H9",
        "copy" to "M8.5 8.5H20V20H8.5zM15.5 8.5V4H4V15.5H8.5",
        "turn" to "M19 12a7 7 0 1 1 -2.3 -5.2M19.5 3.5V8.2H14.8M12 9V15M9 12H15",
        "ruler" to "M3 15.5L15.5 3L21 8.5L8.5 21zM8 10.5L10 12.5M11 7.5L13.5 10M14 4.5L16 6.5",
        "wave" to "M3 14C6 6 9 6 12 12S18 18 21 10",
        "box" to "M4 8L12 4L20 8V17L12 21L4 17zM4 8L12 12L20 8M12 12V21M8 6L16 10",
        "print" to "M7 8V3.5H17V8M5 8H19a2 2 0 0 1 2 2V16H17.5M6.5 16H3V10a2 2 0 0 1 2 -2M7 13.5H17V20.5H7z",
        "pen" to "M4.5 19.5L5.8 14.5L16.5 3.8L20.2 7.5L9.5 18.2zM14 6.3L17.7 10",
        "wipe" to "M9 19.5L3.8 14.3L13.5 4.6L20.4 11.5L12.4 19.5zM8.5 9.6L15.4 16.5M9 19.5H20.5",
        "chat" to "M12 4C7 4 3.5 7.3 3.5 11.5C3.5 13.4 4.2 15.1 5.5 16.4L4.5 20.5L8.9 18.6C9.9 18.9 10.9 19 12 19C17 19 20.5 15.7 20.5 11.5C20.5 7.3 17 4 12 4zM8.5 11.5H8.6M12 11.5H12.1M15.5 11.5H15.6",
        "picture" to "M5 4.5H19V19.5H5zM5 15.5L9.5 11L13.5 15M12 13.5L14.5 11L19 15.5M15 7.8H15.1",
        "pin" to "M12 3C8.3 3 5.8 5.7 5.8 9.1C5.8 13.4 12 21 12 21S18.2 13.4 18.2 9.1C18.2 5.7 15.7 3 12 3zM12 7a2.3 2.3 0 1 0 0.01 0z",
        "mail" to "M3.5 6H20.5V18.5H3.5zM3.5 6.5L12 13L20.5 6.5",
        "book" to "M12 6.5C9.5 4.8 6.5 4.5 3.5 5V18C6.5 17.5 9.5 17.8 12 19.5C14.5 17.8 17.5 17.5 20.5 18V5C17.5 4.5 14.5 4.8 12 6.5zM12 6.5V19.5",
        "stop" to "FM7 6h10a1 1 0 0 1 1 1v10a1 1 0 0 1 -1 1H7a1 1 0 0 1 -1 -1V7a1 1 0 0 1 1 -1z",
        "pinch" to "M7 20.5C5.5 17.5 5 15 5.5 12.5L10.5 6.5M10.5 6.5a2 2 0 0 1 3 2.6L10.5 13M13.5 9L18 6.5a1.9 1.9 0 0 1 1.8 3.3L13 14.5M16 13L17 20.5",
        "point" to "M9.5 13V5a1.6 1.6 0 0 1 3.2 0V11M12.7 11.2a1.5 1.5 0 0 1 3 0V12M15.7 12a1.5 1.5 0 0 1 3 0V15.5C18.7 19 16.6 21 13.5 21C10.6 21 9.2 19.8 7.9 17.5L5.8 14C5 12.6 6.6 11.4 7.7 12.5L9.5 14.4",
        "corner" to "M19.5 11V19.5H11M4.5 13V4.5H13M9 9L15 15",
        "fist" to "M6 11a2 2 0 0 1 2 -2H16.5a2 2 0 0 1 2 2V15C18.5 18.5 16.5 20.5 13 20.5H11.5C8 20.5 6 18.5 6 15zM9.2 9V12.5M12.3 9V12.5M15.4 9V12.5",
        "hands" to "M3.5 12H20.5M7.5 8L3.5 12L7.5 16M16.5 8L20.5 12L16.5 16",
        "two" to "M9 13L6.5 5.2a1.5 1.5 0 0 1 2.9 -0.9L12 11.5M12 11.5L14.2 4.3a1.5 1.5 0 0 1 2.9 0.9L15.2 13.5C17 15 16.5 20.8 12 20.8C9 20.8 6.8 18.6 6.6 16.2C6.5 14.6 7.6 13.4 9 13z",
    )
    private val paths = HashMap<String, Path>()

    fun has(n: String) = n.startsWith("@") && src.containsKey(n.drop(1))

    /** [size]: edge of the field in pixels. */
    fun draw(c: Canvas, name: String, x: Float, y: Float, size: Float, color: Int = Ui.INK, thick: Float = 1.9f) {
        val n = name.removePrefix("@"); val s = src[n] ?: return
        val full = s.startsWith("F")
        val p = paths.getOrPut(n) { PathParser.createPathFromPathData(if (full) s.drop(1) else s) }
        val k = size / 24f
        c.save(); c.translate(x - size / 2, y - size / 2); c.scale(k, k)
        if (full) { Ui.fill.color = color; c.drawPath(p, Ui.fill) } else { Ui.line.color = color; Ui.line.strokeWidth = thick; c.drawPath(p, Ui.line) }
        c.restore()
    }

    fun battery(c: Canvas, x: Float, y: Float, size: Float, level: Float, charging: Boolean) {
        val k = size / 24f
        Ui.line.color = Ui.INK; Ui.line.strokeWidth = 1.9f * k
        c.drawRoundRect(x - 10 * k, y - 5.5f * k, x + 8 * k, y + 5.5f * k, 2.5f * k, 2.5f * k, Ui.line)
        c.drawLine(x + 10.6f * k, y - 1.6f * k, x + 10.6f * k, y + 1.6f * k, Ui.line)
        Ui.fill.color = if (charging) 0xFF4ADE80.toInt() else if (level < 0.2f) 0xFFFF6B6B.toInt() else Ui.INK
        c.drawRoundRect(x - 7.8f * k, y - 3.3f * k, x - 7.8f * k + 13.6f * k * level.coerceIn(0.08f, 1f), y + 3.3f * k, k, k, Ui.fill)
    }
}
