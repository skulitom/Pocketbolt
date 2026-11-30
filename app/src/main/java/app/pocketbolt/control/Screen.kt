package app.pocketbolt.control

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/** One thing on the screen, under the names `uiautomator dump` gives its properties. */
internal class Node(val a: Map<String, String>, val parent: Node?) {
    val kids = ArrayList<Node>()

    /** The thing itself, where it is at hand (an AccessibilityNodeInfo): it can then be worked without touching the screen. */
    var info: Any? = null
    operator fun get(k: String) = a[k].orEmpty()
    fun yes(k: String) = a[k] == "true"
    val own: String get() = listOf(get("text"), get("content-desc"), get("state")).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" / ")
    val acts: Boolean get() = yes("clickable") || yes("checkable") || yes("long-clickable") || yes("editable") || get("class").endsWith("EditText")
    val box: List<Int> = Regex("-?\\d+").findAll(get("bounds")).map { it.value.toInt() }.toList()
    fun has(x: Int, y: Int) = box.size == 4 && x >= box[0] && x < box[2] && y >= box[1] && y < box[3]
}

/** What is on the screen, as a list an agent can read: one line per thing, with where to touch it. */
internal object ScreenText {
    const val FILE = "/data/local/tmp/pocketbolt-screen.xml"

    /** The dump goes to a file first: without a terminal there is no /dev/tty to print it on. */
    const val DUMP = "uiautomator dump $FILE && cat $FILE; r=\$?; rm -f $FILE; exit \$r"

    /** Null if [dump] has no screen in it. */
    fun list(dump: String): String? = parse(dump)?.let(::format)

    private fun parse(dump: String): List<Node>? {
        val from = dump.indexOf("<?xml").takeIf { it >= 0 } ?: dump.indexOf("<hierarchy").takeIf { it >= 0 } ?: return null
        val to = dump.lastIndexOf("</hierarchy>").takeIf { it >= 0 } ?: return null
        val top = ArrayList<Node>()
        var at: Node? = null
        SAXParserFactory.newInstance().newSAXParser().parse(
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
        return top
    }

    fun format(top: List<Node>): String {
        val lines = ArrayList<String>()
        var app = ""
        for (t in top) {
            if (t["package"] != app) {
                app = t["package"]
                lines += "app: $app" + (if (t.box.size == 4) ", ${t.box[2] - t.box[0]}x${t.box[3] - t.box[1]}" else "")
            }
            show(t, lines, HashSet())
        }
        val cut = lines.size - MAX
        return lines.take(MAX).joinToString("\n") + if (cut > 0) "\n[$cut more lines: scroll, and look again]" else ""
    }

    /** The things in the list that have words, with those words. */
    private fun things(n: Node, out: ArrayList<Pair<Node, String>>, told: HashSet<Node>) {
        val inside = if (n.acts && n.own.isEmpty()) words(n, told) else emptyList()
        val label = n.own.ifEmpty { inside.joinToString(" | ") }
        if (n !in told && n.box.size == 4 && (label.isNotEmpty() || n.yes("editable"))) out += n to label
        for (k in n.kids) things(k, out, told)
    }

    /**
     * What somebody means who says [name]: the thing called exactly that, or else the only one whose
     * words contain it. More than one is an answer too: then they have to say it differently.
     */
    fun find(tops: List<Node>, name: String, editable: Boolean = false): List<Pair<Node, String>> {
        val all = ArrayList<Pair<Node, String>>().also { out -> tops.forEach { things(it, out, HashSet()) } }.filter { !editable || it.first.yes("editable") }
        val want = name.trim()
        // What has no words, or the same as something else, can be told by its id.
        if (want.startsWith("#")) return all(tops, want.drop(1)).distinctBy { it.first.box }
        fun same(a: String) = a.trim().equals(want, ignoreCase = true)
        val exact = all.filter { (n, l) -> same(l) || same(n["text"]) || same(n["content-desc"]) || (editable && same(n["id"])) }
        val hits = exact.ifEmpty { all.filter { (n, l) -> l.contains(want, ignoreCase = true) || (editable && n["id"].contains(want, ignoreCase = true)) } }
        // A caption and the button it captions are one thing: the button.
        return hits.filter { it.first.acts }.ifEmpty { hits }.distinctBy { it.first.box }
    }

    private fun all(tops: List<Node>, id: String): List<Pair<Node, String>> =
        tops.flatMap { n -> (if (n["id"] == id) listOf(n to label(n).ifEmpty { "#$id" }) else emptyList()) + all(n.kids, id) }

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
                if (n["id"].isNotEmpty() && (n.yes("editable") || (n.acts && label.isEmpty()))) "#" + n["id"] else null,
            )
            out += "(${(n.box[0] + n.box[2]) / 2},${(n.box[1] + n.box[3]) / 2}) $type" + (if (label.isEmpty()) "" else " \"${label.take(160)}\"") +
                (if (notes.isEmpty()) "" else " [" + notes.joinToString(", ") + "]") +
                (if (n["actions"].isEmpty()) "" else " {" + n["actions"] + "}")
        }
        for (k in n.kids) show(k, out, told)
    }

    private fun words(n: Node, told: HashSet<Node>): List<String> = n.kids.flatMap { k ->
        if (k.acts) emptyList()
        else (if (k.own.isEmpty()) emptyList() else listOf(k.own).also { told += k }) + words(k, told)
    }

    /** What a touch at a point would work, in its own words: the innermost thing there that can be worked, or else the innermost thing. */
    fun at(top: List<Node>, x: Int, y: Int): Node? {
        var hit: Node? = null
        var acting: Node? = null
        fun down(n: Node) {
            if (!n.has(x, y)) return
            hit = n
            if (n.acts) acting = n
            n.kids.forEach(::down)
        }
        top.forEach(::down)
        return acting ?: hit
    }

    fun label(n: Node?): String = n?.run { own.ifEmpty { words(this, HashSet()).joinToString(" | ") } }.orEmpty()

    /** Everything written in a window, for judging what its "OK" would do. */
    fun all(top: List<Node>): String = top.joinToString(" ") { n -> n.own + " " + all(n.kids) }

    private const val MAX = 220
}

/**
 * Which touches are asked about every time. As with [Grave], this guards against slips. It can only
 * go by what is written on the screen, in English.
 */
internal object GraveTouch {
    private val WORDS = Regex(
        "\\b(?:uninstall|delete|erase|remove|clear|wipe|reset|format|factory|pay|buy|purchase|order|checkout|subscribe|donate|transfer|withdraw|bid|trade|" +
            "send|reply|call|dial|post|publish|submit|share|forward|install|sign out|log out|deactivate|disable account|close account|unlock|unpair)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val CONFIRM = Regex("(?:ok|okay|yes|confirm|continue|proceed|agree|accept|allow|next|turn off|turn on|done|got it)\\b.*", RegexOption.IGNORE_CASE)

    /** Where Android and its makers ask for rights, and where money changes hands. */
    private val APPS = Regex(".*(?:permissioncontroller|packageinstaller|com\\.android\\.vending|\\.wallet|walletnfcrel|\\.pay\\b|paisa|payments|\\.bank|banking).*", RegexOption.IGNORE_CASE)

    /** The pages of the settings that decide who may control the phone. */
    private val RIGHTS = Regex("\\b(?:accessibility|device admin|developer options|usb debugging|wireless debugging|unknown (?:apps|sources)|play protect|verify apps|screen lock|fingerprint|face unlock)\\b", RegexOption.IGNORE_CASE)

    fun test(pkg: String, label: String, window: String): Boolean =
        APPS.matches(pkg) || WORDS.containsMatchIn(label) || RIGHTS.containsMatchIn(label) ||
            (CONFIRM.matches(label.trim()) && (WORDS.containsMatchIn(window) || RIGHTS.containsMatchIn(window)))
}
