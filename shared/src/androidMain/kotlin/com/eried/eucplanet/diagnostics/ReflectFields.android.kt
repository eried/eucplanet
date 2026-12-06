package com.eried.eucplanet.diagnostics

import com.eried.eucplanet.platform.format

/**
 * Reflect every declared field of [obj] into a "name: value" dump, sorted by
 * name. Java reflection (not kotlin-reflect) so no extra dependency; synthetic
 * / static fields (Compose `$stable`, companions) are skipped. Used to surface
 * the full internal state of a linked device's snapshot (e.g. WheelData) in the
 * Connections tab.
 */
actual fun reflectFields(obj: Any?): String {
    if (obj == null) return "-"
    val fields = obj.javaClass.declaredFields
        .filter { !it.isSynthetic && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        .sortedBy { it.name }
    return buildString {
        fields.forEach { f ->
            f.isAccessible = true
            val raw = runCatching { f.get(obj) }.getOrNull()
            append(f.name).append(": ").append(formatFieldValue(raw)).append('\n')
        }
    }.trimEnd().ifEmpty { "(no fields)" }
}

private fun formatFieldValue(v: Any?): String = when (v) {
    null -> "-"
    is Float -> "%.3f".format(v)
    is Double -> "%.3f".format(v)
    is List<*> -> v.joinToString(prefix = "[", postfix = "]") { formatFieldValue(it) }
    is FloatArray -> v.joinToString(prefix = "[", postfix = "]") { "%.3f".format(it) }
    is IntArray -> v.joinToString(prefix = "[", postfix = "]")
    else -> v.toString()
}
