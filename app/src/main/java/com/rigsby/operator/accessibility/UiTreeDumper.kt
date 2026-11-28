package com.rigsby.operator.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.rigsby.operator.models.ApiException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Flattens the active window's accessibility tree into a list of visible, meaningful
 * elements (anything with text, a description, or an interaction). No interpretation:
 * the Rigsby server decides what the elements mean.
 */
object UiTreeDumper {
    private const val MAX_NODES = 500
    private const val MAX_DEPTH = 80
    private const val MAX_TEXT = 300

    fun dump(service: AccessibilityService): JSONObject {
        val root = service.rootInActiveWindow
            ?: throw ApiException("no_active_window", "No active window is available")
        val nodes = JSONArray()
        var truncated = false

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (nodes.length() >= MAX_NODES) { truncated = true; return }
            if (depth > MAX_DEPTH || !node.isVisibleToUser) return
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (!bounds.isEmpty && isMeaningful(node)) {
                nodes.put(describe(node, bounds, nodes.length()))
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { visit(it, depth + 1) }
            }
        }
        visit(root, 0)

        return JSONObject()
            .put("package", root.packageName?.toString() ?: JSONObject.NULL)
            .put("nodes", nodes)
            .put("truncated", truncated)
            .put("timestamp_ms", System.currentTimeMillis())
    }

    private fun isMeaningful(node: AccessibilityNodeInfo): Boolean =
        !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank() ||
            node.isClickable || node.isLongClickable || node.isEditable ||
            node.isScrollable || node.isCheckable

    private fun describe(node: AccessibilityNodeInfo, bounds: Rect, index: Int): JSONObject {
        val json = JSONObject()
            .put("index", index)
            .put("class", node.className?.toString()?.substringAfterLast('.') ?: "View")
            .put("bounds", JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
        node.text?.takeIf { it.isNotBlank() }?.let { json.put("text", it.toString().take(MAX_TEXT)) }
        node.contentDescription?.takeIf { it.isNotBlank() }?.let { json.put("desc", it.toString().take(MAX_TEXT)) }
        node.viewIdResourceName?.let { json.put("resource_id", it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.takeIf { it.isNotBlank() }?.let { json.put("hint", it.toString().take(MAX_TEXT)) }
        }
        if (node.isClickable) json.put("clickable", true)
        if (node.isLongClickable) json.put("long_clickable", true)
        if (node.isEditable) json.put("editable", true)
        if (node.isScrollable) json.put("scrollable", true)
        if (node.isCheckable) json.put("checked", node.isChecked)
        if (node.isFocused) json.put("focused", true)
        if (node.isSelected) json.put("selected", true)
        if (node.isPassword) json.put("password", true)
        if (!node.isEnabled) json.put("enabled", false)
        return json
    }
}
