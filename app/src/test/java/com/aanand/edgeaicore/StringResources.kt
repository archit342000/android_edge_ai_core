package com.aanand.edgeaicore

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Reads the app's string resources from disk for the word checks, as Android would give them: quotes and `\'` unescaped. */
internal object StringResources {
    private val VALUES = File("src/main/res/values")

    /** The string [name] in `values/[file]`. */
    fun get(file: String, name: String): String = unescape(find(file, "string", name).textContent)

    /** The [quantity] (`one`, `other`) of the plural [name] in `values/[file]`. */
    fun plural(file: String, name: String, quantity: String): String {
        val items = find(file, "plurals", name).getElementsByTagName("item")
        val item = (0 until items.length).map { items.item(it) as Element }.firstOrNull { it.getAttribute("quantity") == quantity }
            ?: throw AssertionError("$file: the plural $name has no $quantity")
        return unescape(item.textContent)
    }

    private fun find(file: String, tag: String, name: String): Element {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(VALUES, file))
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }.firstOrNull { it.getAttribute("name") == name }
            ?: throw AssertionError("$file has no $tag $name")
    }

    private fun unescape(raw: String): String {
        var text = raw
        if (text.length >= 2 && text.startsWith("\"") && text.endsWith("\"")) text = text.substring(1, text.length - 1)
        return text.replace("\\'", "'").replace("\\\"", "\"")
    }
}
