package com.wludy.rolithax.launcher.desktop

internal class DesktopConsoleHistory {
    private val lines = ArrayDeque<String>()
    private var chars = 0

    fun append(line: String) {
        val text = if (line.length > MAX_LINE) line.take(MAX_LINE) + "…（已截断）" else line
        while (lines.size >= MAX_LINES || chars + text.length > MAX_CHARS) {
            chars -= lines.removeFirst().length
        }
        lines.addLast(text)
        chars += text.length
    }

    fun snapshot(): List<String> = lines.toList()

    fun clear() {
        lines.clear()
        chars = 0
    }

    private companion object {
        const val MAX_LINES = 1000
        const val MAX_LINE = 16 * 1024
        const val MAX_CHARS = 2 * 1024 * 1024
    }
}
