package dev.yoom.simplify.core.caldav

import dev.yoom.simplify.core.google.CalendarSyncError
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory

/** A parsed XML element, with namespaces resolved. Enough of a DOM for WebDAV multistatus bodies. */
class DAVNode(val namespace: String, val name: String, val attributes: Map<String, String> = emptyMap()) {
    val children: MutableList<DAVNode> = mutableListOf()
    private val buffer = StringBuilder()
    val text: String get() = buffer.toString()

    fun child(namespace: String, name: String): DAVNode? = children.firstOrNull { it.namespace == namespace && it.name == name }

    fun children(namespace: String, name: String): List<DAVNode> = children.filter { it.namespace == namespace && it.name == name }

    /** The first element with this name anywhere below, depth first. */
    fun descendant(namespace: String, name: String): DAVNode? {
        for (node in children) {
            if (node.namespace == namespace && node.name == name) return node
            node.descendant(namespace, name)?.let { return it }
        }
        return null
    }

    val trimmedText: String get() = text.trim()

    companion object {
        const val DAV = "DAV:"
        const val CALDAV = "urn:ietf:params:xml:ns:caldav"
        const val APPLE = "http://apple.com/ns/ical/"

        fun parse(data: ByteArray): DAVNode {
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                // As Foundation's XMLParser: no external entities or DTDs fetched from a server's answer.
                for (feature in listOf(
                    "http://xml.org/sax/features/external-general-entities",
                    "http://xml.org/sax/features/external-parameter-entities",
                    "http://apache.org/xml/features/nonvalidating/load-external-dtd",
                )) runCatching { setFeature(feature, false) }
            }
            val stack = mutableListOf<DAVNode>()
            var root: DAVNode? = null
            val handler = object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
                    val attrs = (0 until attributes.length).associate { attributes.getLocalName(it).ifEmpty { attributes.getQName(it) } to attributes.getValue(it) }
                    stack += DAVNode(uri.orEmpty(), localName.orEmpty().ifEmpty { qName.orEmpty() }, attrs)
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    stack.lastOrNull()?.buffer?.appendRange(ch, start, start + length)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val done = stack.removeLastOrNull() ?: return
                    if (stack.isEmpty()) root = done else stack.last().children += done
                }
            }
            try {
                factory.newSAXParser().parse(ByteArrayInputStream(data), handler)
            } catch (_: Exception) {
                throw CalendarSyncError.InvalidResponse
            }
            return root ?: throw CalendarSyncError.InvalidResponse
        }
    }
}

/** One `<response>` of a 207 Multi-Status body. */
data class DAVResponse(
    val href: String,
    /** The response's own status (`404` for a deleted member in a sync report), if it has one. */
    val status: Int?,
    /** The properties that came back with 200. */
    val properties: List<DAVNode>,
) {
    fun property(namespace: String, name: String): DAVNode? = properties.firstOrNull { it.namespace == namespace && it.name == name }

    companion object {
        /** The responses and the sync token of a multistatus body. */
        fun multistatus(data: ByteArray): Pair<List<DAVResponse>, String?> {
            val root = DAVNode.parse(data)
            if (root.namespace != DAVNode.DAV || root.name != "multistatus") throw CalendarSyncError.InvalidResponse
            val responses = root.children(DAVNode.DAV, "response").mapNotNull { node ->
                val href = node.child(DAVNode.DAV, "href")?.trimmedText ?: return@mapNotNull null
                val found = node.children(DAVNode.DAV, "propstat")
                    .filter { status(it.child(DAVNode.DAV, "status")?.text) == 200 }
                    .flatMap { it.child(DAVNode.DAV, "prop")?.children.orEmpty() }
                DAVResponse(href, status(node.child(DAVNode.DAV, "status")?.text), found)
            }
            return responses to root.child(DAVNode.DAV, "sync-token")?.trimmedText
        }

        /** `HTTP/1.1 404 Not Found` → 404. */
        fun status(line: String?): Int? {
            val parts = line?.split(" ")?.filter { it.isNotEmpty() } ?: return null
            return if (parts.size >= 2) parts[1].toIntOrNull() else null
        }
    }
}

/** Safe inside XML text. */
val String.xmlEscaped: String get() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
