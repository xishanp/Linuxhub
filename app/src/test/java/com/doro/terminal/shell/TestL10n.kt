package com.doro.terminal.shell

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Plain-JVM unit tests have no Android resources. This loads the Chinese
 * resource files from disk and exposes them through L10n's test provider so
 * assertions that check message text keep working without a device.
 */
object TestL10n {
    private val values: Map<Int, String> by lazy { load() }

    fun install() {
        L10n.setTestProvider { id, args ->
            val template = values[id] ?: ""
            if (args.isEmpty()) template else String.format(Locale.ROOT, template, *args)
        }
    }

    fun uninstall() {
        L10n.setTestProvider(null)
    }

    private fun load(): Map<Int, String> {
        val resDir = sequenceOf(
            File("src/main/res/values-zh-rCN"),
            File("app/src/main/res/values-zh-rCN"),
        ).firstOrNull { it.isDirectory } ?: return emptyMap()

        val byName = HashMap<String, String>()
        val factory = DocumentBuilderFactory.newInstance()
        resDir.listFiles { file -> file.name.startsWith("strings") && file.name.endsWith(".xml") }
            ?.forEach { file ->
                val doc = factory.newDocumentBuilder().parse(file)
                val nodes = doc.getElementsByTagName("string")
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as? org.w3c.dom.Element ?: continue
                    val name = el.getAttribute("name")
                    if (name.isNotEmpty()) byName[name] = unescape(el.textContent)
                }
            }

        val ids = HashMap<Int, String>()
        val rClass = Class.forName("com.doro.terminal.shell.R\$string")
        rClass.fields.forEach { field ->
            val name = field.name
            val value = byName[name] ?: return@forEach
            ids[field.getInt(null)] = value
        }
        return ids
    }

    private fun unescape(value: String): String {
        var out = value
            .replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\'", "'")
            .replace("\\\"", "\"")
            .replace("\\@", "@")
            .replace("\\?", "?")
        val unicode = Regex("\\\\u([0-9a-fA-F]{4})")
        out = unicode.replace(out) { m -> m.groupValues[1].toInt(16).toChar().toString() }
        return out
    }
}
