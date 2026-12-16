package com.example.voicecompanion.engine

/**
 * Stores notes as one line each: `id<TAB>createdAtMillis<TAB>text`. Backslash, tab, newline and
 * carriage return inside the text are escaped, so a note can contain any characters. Lines that
 * cannot be read are skipped instead of crashing the app.
 */
internal object NoteCodec {
    fun encode(notes: List<Note>): String =
        notes.joinToString("\n") { "${it.id}\t${it.createdAtMillis}\t${escape(it.text)}" }

    fun decode(stored: String): List<Note> {
        if (stored.isEmpty()) return emptyList()
        val notes = ArrayList<Note>()
        for (line in stored.split('\n')) {
            val parts = line.split('\t', limit = 3)
            if (parts.size != 3) continue
            val id = parts[0].toLongOrNull() ?: continue
            val created = parts[1].toLongOrNull() ?: continue
            val text = unescape(parts[2])
            if (text.isBlank()) continue
            notes += Note(id, text, created)
        }
        return notes
    }

    private fun escape(text: String): String {
        val out = StringBuilder(text.length + 8)
        for (c in text) {
            when (c) {
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    private fun unescape(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    '\\' -> out.append('\\')
                    else -> out.append(c).append(text[i + 1])
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}
