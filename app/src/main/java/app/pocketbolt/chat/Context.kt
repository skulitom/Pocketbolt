package app.pocketbolt.chat

/**
 * What an agent has to be told besides the new message. The chat on screen and the conversation
 * the agent has are two things: a message may never have arrived, and a conversation may have had
 * to be started anew. The person sees one chat, and must be able to rely on that.
 */
object Context {
    const val RECAP_CHARS = 12_000

    /** [pending]: sent before, but nothing the agent did since shows that it got them. [recap]: the chat so far, for a conversation that knows none of it. */
    fun compose(recap: String, pending: List<String>, text: String): String = buildString {
        if (recap.isNotEmpty()) {
            append("This chat goes on in a new conversation. What was said in it before, for context:\n<earlier>\n").append(recap).append("\n</earlier>\n\n")
        }
        val before = pending.filter { it.isNotBlank() }
        if (before.isNotEmpty()) {
            append(if (before.size == 1) "The user's message before this one may not have reached you:\n\n" else "The user's messages before this one may not have reached you:\n\n")
            append(before.joinToString("\n\n"))
            if (text.isNotBlank()) append("\n\nAnd now:\n\n")
        }
        append(text)
    }

    /** The end of a conversation as text, newest kept. Without [skip], the messages that are sent in full anyway. */
    fun recap(items: List<Item>, skip: Int, max: Int = RECAP_CHARS): String {
        val lines = items.dropLast(skip).mapNotNull {
            when (it) {
                is Item.User -> "User: " + it.text + it.files.joinToString("") { f -> "\n(attached: ${f.path})" }
                is Item.Text -> if (it.thinking) null else "You: " + it.text.trim()
                is Item.Tool -> "(you ran: ${it.title})"
                is Item.Ask -> "(you asked: ${it.title}; answer: ${it.answer})"
                is Item.RunCard -> "(you suggested a command: run ${it.run})"
                is Item.Note -> null
            }
        }
        // Only worth it if there was an exchange: a lone message is passed on as it is.
        if (items.dropLast(skip).none { it is Item.Text && !it.thinking }) return ""
        val out = ArrayDeque<String>()
        var left = max
        for (l in lines.asReversed()) {
            val short = if (l.length > 3000) l.take(2000) + " [\u2026] " + l.takeLast(900) else l
            if (short.length > left) { out.addFirst("[earlier messages left out]"); break }
            left -= short.length
            out.addFirst(short)
        }
        return out.joinToString("\n\n")
    }
}
