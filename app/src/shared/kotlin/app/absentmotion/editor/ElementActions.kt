package app.absentmotion.editor

import app.absentmotion.model.finiteFloat
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.isKeyframed

internal fun XmlNode.mapTransform(name: String, change: (FloatArray) -> Unit): XmlNode {
    val defaults = if (name == "scale") floatArrayOf(1f, 1f) else floatArrayOf(0f, 0f, 0f)
    fun value(text: String?): String = formatFloats(defaults.copyOf().also { values ->
        val parts = text?.split(',').orEmpty()
        for (i in values.indices) values[i] = parts.getOrNull(i)?.trim()?.finiteFloat() ?: values[i]
        change(values)
    })
    val transform = child("transform") ?: XmlNode("transform")
    val moved = transform.child(name) ?: XmlNode(name)
    val next = (if (moved.isKeyframed) moved else moved.with("value", value(moved["value"])))
        .copy(children = moved.children.map { if (it.name == "kf") it.with("v", value(it["v"])) else it })
    return withChild("transform", transform.withChild(name, next))
}

fun EditorState.unlinkElement() = editSelected { it.copy(node = it.node.with("link", null)) }

fun EditorState.setElementOption(attr: String, value: String) = edit { Scene(it.node.with(attr, value)) }

fun EditorState.markIntroEnd() = edit { s ->
    Scene(s.node.with("retimeIn", timeMs.takeIf { it != 0 }?.toString()).with("retimeOut", s.retimeOut.takeIf { it != 0 && it >= timeMs }?.toString()))
}

fun EditorState.markOutroStart() = edit { s ->
    val end = scene.frameEnd(frame)
    Scene(s.node.with("retimeOut", "$end").with("retimeIn", s.retimeIn.takeIf { it in 1..end }?.toString()))
}
