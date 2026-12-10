package org.tuxjs.core

val BREAKPOINTS = listOf("xs", "sm", "md", "lg", "xl")
fun breakpointOf(width: Int): String = when {
    width < 480 -> "xs"
    width < 768 -> "sm"
    width < 1024 -> "md"
    width < 1280 -> "lg"
    else -> "xl"
}
fun breakpointIndex(name: String?): Int { val i = BREAKPOINTS.indexOf(name?.lowercase() ?: "xs"); return if (i < 0) 0 else i }
data class Viewport(val width: Int = 0, val height: Int = 0, val breakpoint: String = breakpointOf(width)) { companion object { val EMPTY = Viewport() } }
data class LayoutSpec(val type: String = "flow", val columns: Any? = null, val gap: Any? = "sm", val align: String? = null, val density: String? = null, val scroll: String? = "auto") {
    fun columnsAt(bp: String): Int = Layout.number(columns, bp)?.toInt()?.coerceIn(1, 64) ?: 1
    fun gapAt(bp: String): String = Layout.token(gap, bp, "sm")
}
data class Theme(val accent: String? = null, val radius: String? = null, val spacing: Any? = null, val density: String? = null)
fun parseLayout(value: Any?): LayoutSpec {
    val m = value as? Map<*, *> ?: return LayoutSpec()
    return LayoutSpec(type = Fields.str(m, "type", "flow").lowercase(), columns = m["columns"], gap = m["gap"] ?: "sm", align = Fields.strOrNull(m, "align"), density = Fields.strOrNull(m, "density"), scroll = Fields.strOrNull(m, "scroll") ?: "auto")
}
fun parseTheme(value: Any?): Theme { val m = value as? Map<*, *> ?: return Theme(); return Theme(Fields.strOrNull(m,"accent"), Fields.strOrNull(m,"radius"), m["spacing"], Fields.strOrNull(m,"density")) }

object Layout {
    fun number(value: Any?, bp: String): Double? = when (value) {
        null -> null
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        is Map<*, *> -> when (val chosen = choose(value, bp)) { null -> null; is Number -> chosen.toDouble(); is String -> chosen.trim().toDoubleOrNull(); else -> null }
        else -> null
    }
    fun token(value: Any?, bp: String, def: String): String { val chosen = if (value is Map<*, *>) choose(value, bp) else value; return Fields.display(chosen)?.takeIf { it.isNotEmpty() } ?: def }
    fun choose(map: Map<*, *>, bp: String): Any? {
        val wanted = breakpointIndex(bp)
        for (i in wanted downTo 0) if (map.containsKey(BREAKPOINTS[i])) return map[BREAKPOINTS[i]]
        for (i in wanted + 1 until BREAKPOINTS.size) if (map.containsKey(BREAKPOINTS[i])) return map[BREAKPOINTS[i]]
        return null
    }
    fun visible(meta: WidgetMeta, bp: String): Boolean {
        val here = breakpointIndex(bp)
        val show = meta.show?.takeIf { it.isNotEmpty() }?.let { breakpointIndex(it) }
        val hide = meta.hide?.takeIf { it.isNotEmpty() }?.let { breakpointIndex(it) }
        if (show != null && here < show) return false
        if (hide != null && here > hide) return false
        return true
    }
    fun order(meta: WidgetMeta, bp: String): Double = number(meta.order, bp) ?: 0.0
    fun span(meta: WidgetMeta, bp: String): Int = (number(meta.span, bp)?.toInt() ?: 1).coerceAtLeast(1)
    fun flatten(widgets: List<Widget>, bp: String): List<Widget> {
        val sorted = widgets.filter { visible(it.meta, bp) }.sortedBy { order(it.meta, bp) }
        val out = ArrayList<Widget>()
        for (w in sorted) {
            if (w is ContainerW) {
                val children = flatten(w.children, bp)
                when (w.kind) { "tabs" -> children.firstOrNull()?.let { out.add(it) }; else -> out.addAll(children) }
            } else out.add(w)
        }
        return out
    }
    fun all(widgets: List<Widget>): List<Widget> = ArrayList<Widget>().also { out -> fun walk(list: List<Widget>) { for (w in list) { out.add(w); if (w is ContainerW) walk(w.children) } }; walk(widgets) }
}
