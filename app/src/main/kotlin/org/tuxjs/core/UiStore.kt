package org.tuxjs.core

import kotlin.math.max

class UiStore(var json5: Boolean = false) {
    interface Runner {
        fun run(handler: Handler, screenId: String, event: Map<String, Any?>, values: Map<String, Any?>, state: MutableMap<String, Any?>): RunResult
        fun log(level: String, message: String)
        fun emit(name: String, data: Any?)
        fun script(data: String)
        fun error(message: String)
    }
    data class RunResult(val value: Any? = null, val prevented: Boolean = false, val stopped: Boolean = false)

    var runner: Runner? = null
    private val order = mutableListOf<String>()
    private val screens = linkedMapOf<String, Screen>()
    private val values = linkedMapOf<String, String>() // screenId/widgetId -> string
    var viewport: Viewport = Viewport.EMPTY
        private set
    var version: Long = 0
        private set
    private var dirty: Boolean = true

    fun setViewport(width: Int, height: Int) {
        val w = max(0, width); val h = max(0, height)
        val bp = breakpointOf(w)
        val changed = viewport.width != w || viewport.height != h || viewport.breakpoint != bp
        val oldBp = viewport.breakpoint
        viewport = Viewport(w, h, bp)
        if (changed) { dirty = true; version++ }
        if (changed && oldBp != bp) {
            for (id in order.toList()) dispatch(id, "resize", "", bp)
        }
    }

    fun screensSnapshot(): List<Screen> = order.mapNotNull { screens[it] }.map { renderScreen(it) }
    fun screenIds(): List<String> = order.toList()
    fun screen(id: String): Screen? = screens[id]
    fun values(screenId: String): Map<String, Any?> = screens[screenId]?.let { Responses.collectValues(it, values) } ?: emptyMap()
    fun allValues(): Map<String, Any?> = values.toMap()

    fun consumeDirty(): Boolean { val d = dirty; dirty = false; return d }
    fun markDirty() { dirty = true; version++ }

    fun clear(screenId: String) {
        if (!screens.containsKey(screenId)) return
        dispatch(screenId, "unmount", "", null)
        screens.remove(screenId)
        order.remove(screenId)
        clearValues(screenId)
        dirty = true; version++
    }

    fun clearAll() {
        for (id in order.toList()) clear(id)
    }

    fun applyJson(text: String): String? {
        return try {
            val root = Json.parse(text, json5) as? Map<*, *> ?: return "le document doit être un objet JSON"
            @Suppress("UNCHECKED_CAST")
            apply(root as Map<String, Any?>)
        } catch (e: Exception) {
            e.message ?: "JSON invalide"
        }
    }

    fun apply(document: Map<String, Any?>): String? {
        val screenId = (document["id"] as? String)?.ifBlank { "main" } ?: "main"
        val mode = (document["mode"] as? String)?.lowercase() ?: "replace"
        if (mode == "clear") { clear(screenId); return null }
        if (!document.containsKey("widgets") && !document.containsKey("type")) return null

        val old = screens[screenId]
        val docs = WidgetParser.docsOf(document)
        val mergedDocs: List<Map<String, Any?>> = when {
            mode == "append" && old != null -> old.docs + docs
            mode == "update" && old != null -> mergeDocs(old.docs, docs)
            else -> docs
        }

        val state = linkedMapOf<String, Any?>()
        if (old != null) state.putAll(old.state)
        (document["state"] as? Map<*, *>)?.forEach { (k, v) -> if (k != null) state[k.toString()] = v }

        val screen = Screen(
            id = screenId,
            title = when {
                document.containsKey("title") -> Fields.display(document["title"])
                else -> old?.title
            },
            widgets = WidgetParser.parseAll(mergedDocs),
            icon = when {
                document.containsKey("icon") -> Icons.parse(document["icon"]) ?: old?.icon
                else -> old?.icon
            },
            docs = mergedDocs,
            layout = if (document.containsKey("layout")) parseLayout(document["layout"]) else old?.layout ?: LayoutSpec(),
            theme = if (document.containsKey("theme")) parseTheme(document["theme"]) else old?.theme ?: Theme(),
            state = state,
            on = if (document.containsKey("on")) Handlers.parseOn(document["on"]) else old?.on ?: emptyMap(),
        )

        val isNew = old == null
        screens[screenId] = screen
        if (isNew) order.add(screenId)
        if (Fields.bool(document, "reset", false)) clearValues(screenId)
        syncDefaults(screen)
        dirty = true; version++
        if (isNew) dispatch(screenId, "mount", "", null)
        return null
    }

    fun update(screenId: String, patch: Map<String, Any?>, forcedMode: String? = null): String? {
        val doc = LinkedHashMap<String, Any?>()
        doc.putAll(patch)
        doc["id"] = screenId
        doc["mode"] = forcedMode ?: ((patch["mode"] as? String)?.lowercase() ?: "update")
        return apply(doc)
    }

    fun setWidget(screenId: String, widgetId: String, patch: Map<String, Any?>): String? {
        val screen = screens[screenId] ?: return "écran inconnu: $screenId"
        var found = false
        val newDocs = screen.docs.map { d ->
            val copy = linkedMapOf<String, Any?>(); copy.putAll(d)
            if (patchWidgetDoc(copy, widgetId, patch)) { found = true; copy } else copy
        }.toMutableList()
        if (found) {
            // Widget found (possibly nested): replace docs directly to avoid
            // mergeDocs treating a nested widget as a new top-level widget.
            return apply(linkedMapOf("id" to screenId, "mode" to "replace", "widgets" to newDocs))
        }
        val doc = linkedMapOf<String, Any?>(); doc.putAll(patch); doc["id"] = widgetId
        newDocs.add(doc)
        return apply(linkedMapOf("id" to screenId, "mode" to "update", "widgets" to newDocs))
    }

    fun render(screenId: String = "") {
        if (screenId.isBlank()) {
            for ((id, s) in screens.toMap()) screens[id] = s.copy(widgets = WidgetParser.parseAll(s.docs))
        } else {
            val s = screens[screenId] ?: return
            screens[screenId] = s.copy(widgets = WidgetParser.parseAll(s.docs))
        }
        dirty = true; version++
    }

    fun setValue(screenId: String, widgetId: String, value: String, commit: Boolean) {
        values[Responses.valueKey(screenId, widgetId)] = value
        val w = screens[screenId]?.let { findWidget(it.widgets, widgetId) }
        val eventValue: Any? = if (w is CheckboxW) (value == "true" || value == "1") else value
        dispatch(screenId, if (commit) "change" else "input", widgetId, eventValue)
    }

    fun click(screenId: String, widgetId: String) {
        dispatch(screenId, "click", widgetId, widgetId)
    }

    fun focus(screenId: String, widgetId: String, focused: Boolean) {
        dispatch(screenId, if (focused) "focus" else "blur", widgetId, null)
    }

    private fun mergeDocs(old: List<Map<String, Any?>>, patches: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val result = old.map { LinkedHashMap(it) }.toMutableList()
        val index = HashMap<String, Int>()
        old.forEachIndexed { i, d -> WidgetParser.docId(d)?.let { index[it] = i } }
        for (patch in patches) {
            val id = WidgetParser.docId(patch)
            val at = id?.let { index[it] }
            if (at != null) {
                val merged = LinkedHashMap(result[at])
                for ((k, v) in patch) merged[k] = v
                result[at] = merged
            } else {
                result.add(LinkedHashMap(patch))
                if (id != null) index[id] = result.size - 1
            }
        }
        return result
    }

    private fun patchWidgetDoc(doc: MutableMap<String, Any?>, widgetId: String, patch: Map<String, Any?>): Boolean {
        if (Fields.str(doc, "id") == widgetId) { for ((k,v) in patch) doc[k] = v; return true }
        val children = (doc["children"] as? MutableList<*>) ?: (doc["children"] as? List<*>)
        if (children != null) {
            val mutable = children.toMutableList()
            var changed = false
            for (i in mutable.indices) {
                val child = mutable[i] as? Map<*, *> ?: continue
                val cm = LinkedHashMap<String, Any?>(); child.forEach { (k,v) -> if (k != null) cm[k.toString()] = v }
                if (patchWidgetDoc(cm, widgetId, patch)) { mutable[i] = cm; changed = true; break }
            }
            if (changed) { doc["children"] = mutable; return true }
        }
        return false
    }

    private fun findWidget(widgets: List<Widget>, id: String): Widget? {
        for (w in widgets) {
            if (widgetId(w) == id) return w
            if (w is ContainerW) { val f = findWidget(w.children, id); if (f != null) return f }
        }
        return null
    }

    private fun clearValues(screenId: String) {
        val prefix = "$screenId/"
        val keys = values.keys.filter { it.startsWith(prefix) }
        for (k in keys) values.remove(k)
    }

    private fun syncDefaults(screen: Screen) {
        val vals = Responses.collectValues(screen, values)
        for (w in Layout.all(screen.widgets)) {
            val def = when (w) { is InputW -> w.default; is SelectW -> w.effectiveDefault(); is CheckboxW -> w.default.toString(); else -> continue }
            val id = widgetId(w) ?: continue
            val key = Responses.valueKey(screen.id, id)
            if (!values.containsKey(key)) values[key] = (vals[id]?.let { Fields.display(it) } ?: def)
        }
    }

    private fun renderScreen(screen: Screen): Screen {
        fun filterWidget(w: Widget): Widget? {
            if (!Layout.visible(w.meta, viewport.breakpoint)) return null
            if (w is ContainerW) {
                val children = w.children.mapNotNull { filterWidget(it) }.sortedBy { Layout.order(it.meta, viewport.breakpoint) }
                return w.copy(children = children)
            }
            return w
        }
        val filtered = screen.widgets.mapNotNull { filterWidget(it) }.sortedBy { Layout.order(it.meta, viewport.breakpoint) }
        return screen.copy(widgets = filtered)
    }

    private fun dispatch(screenId: String, type: String, widgetId: String, value: Any?) {
        val screen = screens[screenId] ?: return
        val valuesObj = Responses.collectValues(screen, values)
        val event = linkedMapOf<String, Any?>(
            "type" to type,
            "screen" to screenId,
            "widget" to if (widgetId.isBlank()) null else widgetId,
            "value" to value,
            "values" to valuesObj,
            "state" to LinkedHashMap(screen.state),
            "breakpoint" to viewport.breakpoint,
            "time" to isoNow(),
        )
        val widget = if (widgetId.isBlank()) null else findWidget(screen.widgets, widgetId)
        val handlers = mutableListOf<Handler>()
        if (widget != null) handlers.addAll(widget.meta.on[type] ?: emptyList())
        handlers.addAll(screen.on[type] ?: emptyList())

        var stopped = false
        for (h in handlers) {
            if (stopped) break
            if (!matches(h.match, widget, screen)) continue
            if (h.lang != "js") { runner?.error("unsupported language: ${h.lang}"); continue }
            val stateCopy = LinkedHashMap(screen.state)
            val result = runner?.run(h, screenId, event, valuesObj, stateCopy)
            val cur = screens[screenId]
            if (cur != null) { cur.state.clear(); cur.state.putAll(stateCopy) }
            val rv = result?.value
            when (rv) {
                is Map<*, *> -> @Suppress("UNCHECKED_CAST") update(screenId, rv as Map<String, Any?>, "update")
                is String -> runner?.script(rv)
            }
            if (result?.stopped == true) stopped = true
        }
    }

    private fun matches(selector: String, widget: Widget?, screen: Screen): Boolean {
        val s = selector.trim()
        if (s.isEmpty() || s == "*") return true
        if (s.startsWith("#")) { val target = s.substring(1); return target == (widget?.let { widgetId(it) } ?: screen.id) }
        if (s.startsWith(".")) { val token = s.substring(1); val cls = widget?.meta?.cssClass ?: return false; return cls.split(Regex("\\s+")).contains(token) }
        return if (widget != null) s == widgetTypeName(widget) else s == screen.id
    }

    private fun widgetTypeName(w: Widget): String = when (w) { is TextW -> "text"; is DividerW -> "divider"; is TableW -> "table"; is KvW -> "kv"; is ButtonW -> "button"; is InputW -> "input"; is SelectW -> "select"; is CheckboxW -> "checkbox"; is ProgressW -> "progress"; is ImageW -> "image"; is ContainerW -> w.kind; is UnknownW -> w.type }

    private fun isoNow(): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return f.format(java.util.Date())
    }
}
