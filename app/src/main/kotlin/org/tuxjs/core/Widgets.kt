package org.tuxjs.core

data class Handler(
    val match: String = "*",
    val lang: String = "js",
    val code: String? = null,
    val call: String? = null,
)

object Handlers {
    fun parseOn(value: Any?): Map<String, List<Handler>> {
        val m = value as? Map<*, *> ?: return emptyMap()
        val out = LinkedHashMap<String, List<Handler>>()
        for ((k, v) in m) {
            val name = k?.toString()?.lowercase()?.trim().orEmpty()
            if (name.isEmpty()) continue
            val list = when (v) {
                is Map<*, *> -> listOf(parseHandler(v))
                is List<*> -> v.mapNotNull { (it as? Map<*, *>)?.let(::parseHandler) }
                else -> emptyList()
            }
            if (list.isNotEmpty()) out[name] = list
        }
        return out
    }
    private fun parseHandler(m: Map<*, *>): Handler = Handler(
        match = Fields.str(m, "match", "*").ifBlank { "*" },
        lang = Fields.str(m, "lang", "js").lowercase(),
        code = (m["code"] as? String) ?: Fields.display(m["code"]),
        call = Fields.strOrNull(m, "call"),
    )
}

sealed class Widget { abstract val meta: WidgetMeta }
data class WidgetMeta(
    val id: String? = null,
    val span: Any? = null,
    val order: Any? = null,
    val show: String? = null,
    val hide: String? = null,
    val grow: Boolean = false,
    val cssClass: String? = null,
    val on: Map<String, List<Handler>> = emptyMap(),
)

data class TextW(val text: String, val style: String, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class DividerW(override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class TableW(val columns: List<String>, val rows: List<List<String>>, val dense: Boolean = false, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class KvW(val items: List<Pair<String, String>>, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class ButtonW(val id: String, val label: String, val send: String?, val newline: Boolean, val style: String, val confirm: String?, val icon: IconRef? = null, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class InputW(val id: String, val label: String, val placeholder: String, val default: String, val secret: Boolean, val numeric: Boolean, val kind: String = "text", val width: String? = null, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class Option(val label: String, val value: String)
data class SelectW(val id: String, val label: String, val options: List<Option>, val default: String, override val meta: WidgetMeta = WidgetMeta()) : Widget() { fun effectiveDefault(): String = default.ifEmpty { options.firstOrNull()?.value ?: "" } }
data class CheckboxW(val id: String, val label: String, val default: Boolean, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class ProgressW(val label: String, val fraction: Float?, val text: String, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class ImageW(val src: String, val alt: String, val width: Int?, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class ContainerW(val kind: String, val children: List<Widget>, val columns: Any? = null, val label: String? = null, override val meta: WidgetMeta = WidgetMeta()) : Widget()
data class UnknownW(val type: String, override val meta: WidgetMeta = WidgetMeta()) : Widget()

data class Screen(
    val id: String,
    val title: String?,
    val widgets: List<Widget>,
    val icon: IconRef? = null,
    val docs: List<Map<String, Any?>> = emptyList(),
    val layout: LayoutSpec = LayoutSpec(),
    val theme: Theme = Theme(),
    val state: MutableMap<String, Any?> = linkedMapOf(),
    val on: Map<String, List<Handler>> = emptyMap(),
)

object Fields {
    fun display(v: Any?): String? = when (v) {
        null -> null
        is String -> v
        is Boolean -> v.toString()
        is Double -> if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Number -> v.toString()
        else -> Json.write(v)
    }
    fun str(m: Map<*, *>, key: String, def: String = ""): String = display(m[key]) ?: def
    fun strOrNull(m: Map<*, *>, key: String): String? = display(m[key])?.takeIf { it.isNotEmpty() }
    fun bool(m: Map<*, *>, key: String, def: Boolean = false): Boolean = (m[key] as? Boolean) ?: def
    fun num(m: Map<*, *>, key: String): Double? = (m[key] as? Number)?.toDouble()
}

object WidgetParser {
    fun docId(m: Map<*, *>): String? = (m["id"] as? String)?.takeIf { it.isNotEmpty() }
    fun docsOf(block: Map<*, *>): List<Map<String, Any?>> {
        val list = block["widgets"] as? List<*>
        if (list == null) return if (block.containsKey("type")) listOf(block.entries.associate { it.key.toString() to it.value }) else emptyList()
        return list.mapNotNull { w -> (w as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } }
    }
    fun parseAll(docs: List<Map<String, Any?>>): List<Widget> = docs.map { parse(it) }
    fun parse(m: Map<*, *>): Widget {
        val type = Fields.str(m, "type").lowercase()
        val ownsId = type !in setOf("button", "input", "select", "checkbox")
        val meta = WidgetMeta(id = if (ownsId) docId(m) else null, span = m["span"], order = m["order"], show = Fields.strOrNull(m, "show"), hide = Fields.strOrNull(m, "hide"), grow = Fields.bool(m, "grow"), cssClass = Fields.strOrNull(m, "class"), on = Handlers.parseOn(m["on"]))
        return when (type) {
            "text" -> TextW(Fields.str(m, "text"), Fields.str(m, "style", "normal").lowercase(), meta)
            "divider" -> DividerW(meta)
            "table" -> TableW((m["columns"] as? List<*>)?.map { Fields.display(it) ?: "" } ?: emptyList(), (m["rows"] as? List<*>)?.map { r -> (r as? List<*>)?.map { Fields.display(it) ?: "" } ?: listOf(Fields.display(r) ?: "") } ?: emptyList(), Fields.bool(m, "dense"), meta)
            "kv" -> KvW(parseKv(m["items"]), meta)
            "button" -> ButtonW(id = Fields.str(m, "id", Fields.str(m, "label")), label = Fields.str(m, "label").ifEmpty { Fields.str(m, "id") }, send = if (m.containsKey("send")) Fields.str(m, "send") else null, newline = Fields.bool(m, "newline", true), style = Fields.str(m, "style", "primary").lowercase(), confirm = when (val c = m["confirm"]) { null, false -> null; true -> ""; else -> Fields.display(c) }, icon = Icons.parse(m["icon"]), meta = meta)
            "input" -> { val kind = resolveInputKind(m); val width = when (val wv = m["width"]) { is String -> wv.takeIf { it.isNotBlank() }; is Number -> wv.toInt().takeIf { it > 0 }?.toString(); else -> null }; InputW(Fields.str(m, "id"), Fields.str(m, "label"), Fields.str(m, "placeholder"), Fields.str(m, "default"), kind == "password", kind == "number", kind, width, meta) }
            "select" -> SelectW(Fields.str(m, "id"), Fields.str(m, "label"), (m["options"] as? List<*>)?.mapNotNull { parseOption(it) } ?: emptyList(), Fields.str(m, "default"), meta)
            "checkbox" -> CheckboxW(Fields.str(m, "id"), Fields.str(m, "label"), Fields.bool(m, "default"), meta)
            "progress" -> { val f = Fields.num(m, "value") ?: Fields.num(m, "percent")?.div(100.0); ProgressW(Fields.str(m, "label"), f?.coerceIn(0.0, 1.0)?.toFloat(), Fields.str(m, "text"), meta) }
            "image" -> ImageW(Fields.str(m, "src"), Fields.str(m, "alt"), Fields.num(m, "width")?.toInt()?.takeIf { it > 0 }, meta)
            "row", "column", "grid", "tabs" -> ContainerW(type, (m["children"] as? List<*>)?.mapNotNull { (it as? Map<*, *>)?.let(::parse) } ?: emptyList(), m["columns"], Fields.strOrNull(m, "label"), meta)
            else -> UnknownW(type, meta)
        }
    }
    private fun resolveInputKind(m: Map<*, *>): String { val kind = Fields.str(m, "kind").lowercase(); if (kind in setOf("text","password","number","email","search")) return kind; return when { Fields.bool(m,"secret") -> "password"; Fields.bool(m,"numeric") -> "number"; else -> "text" } }
    private fun parseOption(o: Any?): Option? = when (o) { null -> null; is Map<*, *> -> { val value = Fields.str(o, "value", Fields.str(o, "label")); Option(Fields.str(o, "label", value), value) }; else -> Fields.display(o)?.let { Option(it, it) } }
    private fun parseKv(items: Any?): List<Pair<String, String>> = when (items) {
        is Map<*, *> -> items.entries.map { (k, v) -> k.toString() to (Fields.display(v) ?: "") }
        is List<*> -> items.mapNotNull { e -> when (e) { is Map<*, *> -> Fields.str(e, "k") to Fields.str(e, "v"); is List<*> -> (Fields.display(e.getOrNull(0)) ?: "") to (Fields.display(e.getOrNull(1)) ?: ""); else -> null } }
        else -> emptyList()
    }
}

fun widgetId(w: Widget): String? = when (w) { is ButtonW -> w.id.takeIf { it.isNotEmpty() }; is InputW -> w.id.takeIf { it.isNotEmpty() }; is SelectW -> w.id.takeIf { it.isNotEmpty() }; is CheckboxW -> w.id.takeIf { it.isNotEmpty() }; else -> w.meta.id }

object Responses {
    fun valueKey(screenId: String, widgetId: String) = "$screenId/$widgetId"
    fun collectValues(screen: Screen, stored: Map<String, String>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for (w in Layout.all(screen.widgets)) {
            when (w) {
                is InputW -> if (w.id.isNotEmpty()) out[w.id] = stored[valueKey(screen.id, w.id)] ?: w.default
                is SelectW -> if (w.id.isNotEmpty()) out[w.id] = stored[valueKey(screen.id, w.id)] ?: w.effectiveDefault()
                is CheckboxW -> if (w.id.isNotEmpty()) out[w.id] = (stored[valueKey(screen.id, w.id)] ?: w.default.toString()) == "true"
                else -> {}
            }
        }
        return out
    }
}



