package com.usbprint.core

object PageRanges {
    /** "1-3, 5, 8-10" → [1..3, 5..5, 8..10]. Empty text = all pages (empty list). */
    fun parse(text: String): List<IntRange> {
        if (text.isBlank()) return emptyList()
        return text.split(',').map { part ->
            val m = Regex("^\\s*(\\d+)\\s*(?:-\\s*(\\d+))?\\s*$").find(part) ?: throw IllegalArgumentException("Invalid page range \"${part.trim()}\"")
            val a = m.groupValues[1].toInt()
            val b = if (m.groupValues[2].isEmpty()) a else m.groupValues[2].toInt()
            require(a >= 1 && b >= a) { "Invalid page range \"${part.trim()}\"" }
            a..b
        }
    }
}
