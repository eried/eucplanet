package com.eried.eucplanet.diagnostics

/**
 * Kotlin/Native has no field reflection: a data class (WheelData among them)
 * lists its fields in its own toString, which is what the Connections tab
 * shows, one per line.
 */
actual fun reflectFields(obj: Any?): String {
    if (obj == null) return "-"
    val text = obj.toString()
    val open = text.indexOf('(')
    if (open < 0 || !text.endsWith(")")) return text
    return text.substring(open + 1, text.length - 1).split(", ").joinToString("\n") { it.replaceFirst("=", ": ") }
}
