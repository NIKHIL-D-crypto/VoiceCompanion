package com.example.voicecompanion.engine

/** Turns spoken numbers into digits: "twenty five times four" becomes "25 times 4". */
internal object NumberWords {
    private enum class Kind { UNIT, TEEN, TENS, HUNDRED, SCALE }

    private class Word(val value: Long, val kind: Kind)

    private val words: Map<String, Word> = buildMap {
        listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
            .forEachIndexed { i, w -> put(w, Word(i.toLong(), Kind.UNIT)) }
        listOf(
            "ten", "eleven", "twelve", "thirteen", "fourteen",
            "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
        ).forEachIndexed { i, w -> put(w, Word(10L + i, Kind.TEEN)) }
        listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
            .forEachIndexed { i, w -> put(w, Word(20L + 10L * i, Kind.TENS)) }
        put("hundred", Word(100, Kind.HUNDRED))
        put("thousand", Word(1_000, Kind.SCALE))
        put("million", Word(1_000_000, Kind.SCALE))
    }

    private val aScale = Regex("\\ba (hundred|thousand|million)\\b")

    /** Which word kinds may follow each other inside one number ("twenty five", "two hundred"). */
    private fun allowed(last: Kind?, next: Kind): Boolean = when (last) {
        null -> next != Kind.SCALE
        Kind.UNIT, Kind.TEEN -> next == Kind.HUNDRED || next == Kind.SCALE
        Kind.TENS -> next == Kind.UNIT || next == Kind.SCALE
        Kind.HUNDRED -> next != Kind.HUNDRED
        Kind.SCALE -> next == Kind.UNIT || next == Kind.TEEN || next == Kind.TENS
    }

    /** Reads one number starting at [start]. Returns its value and the index after it, or null. */
    private fun readNumber(tokens: List<String>, start: Int): Pair<Long, Int>? {
        val first = words[tokens[start]] ?: return null
        if (first.kind == Kind.SCALE) return null
        var total = 0L
        var current = 0L
        var last: Kind? = null
        var i = start
        while (i < tokens.size) {
            val token = tokens[i]
            var word = words[token]
            if (word == null && token == "and" && (last == Kind.HUNDRED || last == Kind.SCALE) && i + 1 < tokens.size) {
                // "one hundred and five": skip the "and" only when a smaller number follows.
                val next = words[tokens[i + 1]]
                if (next != null && (next.kind == Kind.UNIT || next.kind == Kind.TEEN || next.kind == Kind.TENS)) {
                    i++
                    word = next
                }
            }
            if (word == null || !allowed(last, word.kind)) break
            when (word.kind) {
                Kind.UNIT, Kind.TEEN, Kind.TENS -> current += word.value
                Kind.HUNDRED -> current = (if (current == 0L) 1L else current) * 100
                Kind.SCALE -> {
                    total += (if (current == 0L) 1L else current) * word.value
                    current = 0
                }
            }
            last = word.kind
            i++
        }
        return Pair(total + current, i)
    }

    /** "point five" or "point 5" after a whole number. Returns the digits and the next index. */
    private fun readDecimalDigits(tokens: List<String>, pointIndex: Int): Pair<String, Int>? {
        if (pointIndex >= tokens.size || tokens[pointIndex] != "point") return null
        val digits = StringBuilder()
        var j = pointIndex + 1
        while (j < tokens.size) {
            val word = words[tokens[j]]
            val token = tokens[j]
            if (word != null && word.kind == Kind.UNIT) {
                digits.append(word.value)
            } else if (token.length == 1 && token[0].isDigit()) {
                digits.append(token)
            } else {
                break
            }
            j++
        }
        return if (digits.isEmpty()) null else Pair(digits.toString(), j)
    }

    fun replaceWords(text: String): String {
        val tokens = aScale.replace(text) { "one ${it.groupValues[1]}" }
            .split(' ')
            .filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            val run = readNumber(tokens, i)
            if (run != null) {
                var text2 = run.first.toString()
                var next = run.second
                readDecimalDigits(tokens, next)?.let {
                    text2 += "." + it.first
                    next = it.second
                }
                out.add(text2)
                i = next
            } else if (token.isNotEmpty() && token.all { it.isDigit() }) {
                var text2 = token
                var next = i + 1
                readDecimalDigits(tokens, next)?.let {
                    text2 += "." + it.first
                    next = it.second
                }
                out.add(text2)
                i = next
            } else {
                out.add(token)
                i++
            }
        }
        return out.joinToString(" ")
    }
}
