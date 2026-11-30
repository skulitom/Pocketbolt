package app.pocketbolt.control

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/** What `uiautomator dump` says is on the screen, as a list an agent can read: one line per thing, with where to touch it. */
internal object ScreenText {
    const val FILE = "/data/local/tmp/pocketbolt-screen.xml"

    /** The dump goes to a file first: without a terminal there is no /dev/tty to print it on. */
    const val DUMP = "uiautomator dump $FILE && cat $FILE; r=\$?; rm -f $FILE; exit \$r"

    private class Node(val a: Map<String, String>, val parent: Node?) {
        val kids = ArrayList<Node>()
        operator fun get(k: String) = a[k].orEmpty()
        fun yes(k: String) = a[k] == "true"
        val own: String get() = listOf(get("text"), get("content-desc")).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" / ")
        val acts: Boolean get() = yes("clickable") || yes("checkable") || yes("long-clickable") || get("class").endsWith("EditText")
        val box: List<Int> = Regex("-?\\d+").findAll(get("bounds")).map { it.value.toInt() }.toList()
    }

    /** Null if [dump] has no screen in it. */
    fun list(dump: String): String? {
        val from = dump.indexOf("<?xml").takeIf { it >= 0 } ?: dump.indexOf("<hierarchy").takeIf { it >= 0 } ?: return null
        val to = dump.lastIndexOf("</hierarchy>").takeIf { it >= 0 } ?: return null
        val top = ArrayList<Node>()
        var at: Node? = null
        val f = SAXParserFactory.newInstance()
        f.newSAXParser().parse(
            InputSource(StringReader(dump.substring(from, to + "</hierarchy>".length))),
            object : DefaultHandler() {
                override fun startElement(uri: String?, local: String?, name: String?, a: Attributes) {
                    if ((name.orEmpty().ifEmpty { local }) != "node") return
                    val n = Node((0 until a.length).associate { a.getQName(it).ifEmpty { a.getLocalName(it) } to a.getValue(it) }, at)
                    at?.kids?.add(n) ?: top.add(n)
                    at = n
                }

                override fun endElement(uri: String?, local: String?, name: String?) {
                    if ((name.orEmpty().ifEmpty { local }) == "node") at = at?.parent
                }

                // Nothing outside the dump itself is ever read.
                override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
            },
        )
        val lines = ArrayList<String>()
        for (t in top) {
            if (lines.lastOrNull() != t["package"]) lines += "app: ${t["package"]}" + (if (t.box.size == 4) ", ${t.box[2] - t.box[0]}x${t.box[3] - t.box[1]}" else "")
            show(t, lines, HashSet())
        }
        val cut = lines.size - MAX
        return lines.take(MAX).joinToString("\n") + if (cut > 0) "\n[$cut more lines: scroll, and look again]" else ""
    }

    private fun show(n: Node, out: ArrayList<String>, told: HashSet<Node>) {
        val type = n["class"].substringAfterLast('.')
        // What has no words of its own is called by the words inside it.
        val inside = if (n.acts && n.own.isEmpty()) words(n, told) else emptyList()
        val label = n.own.ifEmpty { inside.joinToString(" | ") }
        if (n !in told && (label.isNotEmpty() || n.acts || n.yes("scrollable")) && n.box.size == 4) {
            val notes = listOfNotNull(
                if (n.yes("checkable")) (if (n.yes("checked")) "on" else "off") else null,
                if (n.yes("password")) "password" else null,
                if (n.yes("focused")) "focused" else null,
                if (n.yes("selected")) "selected" else null,
                if (n["enabled"] == "false") "disabled" else null,
                if (n.yes("scrollable")) "scrolls" else null,
                if (!n.acts && label.isNotEmpty()) "text" else null,
            )
            out += "(${(n.box[0] + n.box[2]) / 2},${(n.box[1] + n.box[3]) / 2}) $type" + (if (label.isEmpty()) "" else " \"${label.take(160)}\"") +
                (if (notes.isEmpty()) "" else " [" + notes.joinToString(", ") + "]")
        }
        for (k in n.kids) show(k, out, told)
    }

    private fun words(n: Node, told: HashSet<Node>): List<String> = n.kids.flatMap { k ->
        if (k.acts) emptyList()
        else (if (k.own.isEmpty()) emptyList() else listOf(k.own).also { told += k }) + words(k, told)
    }

    private const val MAX = 220
}
