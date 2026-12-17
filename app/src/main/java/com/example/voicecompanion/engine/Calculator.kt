package com.example.voicecompanion.engine

import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

internal sealed class MathToken {
    data class Num(val text: String) : MathToken() {
        val value: Double get() = text.toDouble()
    }

    /** One of + - * / ^ % ( ) */
    data class Op(val symbol: Char) : MathToken()
}

internal class CalcException(message: String) : Exception(message)

/** The sum as shown in the chat and as read aloud. */
internal class RenderedSum(val display: String, val spoken: String)

/**
 * A small, safe calculator. It never evaluates arbitrary code: input is turned into number and
 * operator tokens, and anything else is rejected.
 */
internal object Calculator {
    private val wordOperators = listOf(
        Regex("\\bto the power of\\b") to " ^ ",
        Regex("\\bto the power\\b") to " ^ ",
        Regex("\\bsquared\\b") to " ^ 2 ",
        Regex("\\bcubed\\b") to " ^ 3 ",
        Regex("\\bmultiplied by\\b") to " * ",
        Regex("\\btimes\\b") to " * ",
        Regex("\\bdivided by\\b") to " / ",
        Regex("\\bover\\b") to " / ",
        Regex("\\bplus\\b") to " + ",
        Regex("\\bminus\\b") to " - ",
        Regex("\\bnegative\\b") to " - ",
        Regex("%\\s*of\\b") to " % * ",
        Regex("\\bpercent of\\b") to " % * ",
        Regex("\\bpercent\\b") to " % ",
        Regex("(?<=\\d)\\s*x\\s*(?=[\\d(])") to " * ",
    )
    private val thousandsComma = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")
    private val tokenRegex = Regex("\\d+(?:\\.\\d+)?|\\.\\d+|[+\\-*/^()%]")

    /** Returns the tokens, or null when the text is not made only of numbers and operators. */
    fun tokenize(raw: String): List<MathToken>? {
        var s = NumberWords.replaceWords(raw.lowercase(Locale.ROOT))
        s = s.replace('\u00D7', '*').replace('\u00F7', '/')
            .replace('\u2212', '-').replace('\u2013', '-').replace('\u2014', '-')
        s = thousandsComma.replace(s, "")
        for ((regex, replacement) in wordOperators) s = regex.replace(s, replacement)
        s = s.trim()
        val tokens = ArrayList<MathToken>()
        var pos = 0
        while (pos < s.length) {
            if (s[pos].isWhitespace()) {
                pos++
                continue
            }
            val match = tokenRegex.matchAt(s, pos) ?: return null
            val text = match.value
            tokens += if (text[0].isDigit() || text[0] == '.') MathToken.Num(text) else MathToken.Op(text[0])
            pos = match.range.last + 1
        }
        return if (tokens.any { it is MathToken.Num }) tokens else null
    }

    fun hasOperator(tokens: List<MathToken>): Boolean =
        tokens.any { it is MathToken.Op && it.symbol != '(' && it.symbol != ')' }

    private const val MAX_TOKENS = 100

    fun evaluate(tokens: List<MathToken>): Double {
        if (tokens.size > MAX_TOKENS) throw CalcException("That sum is too long for me.")
        val parser = ExpressionParser(tokens)
        val value = parser.parseExpression()
        if (parser.hasMore()) throw CalcException("That sum doesn't look complete.")
        if (value.isNaN()) throw CalcException("That doesn't have a real answer.")
        if (value.isInfinite()) throw CalcException("That number is too big for me.")
        return value
    }

    /** Up to 15 significant digits, no trailing zeros ("0.1 + 0.2" is 0.3, not 0.30000000000000004). */
    fun format(value: Double, digits: Int = 15): String {
        if (value == 0.0) return "0"
        val rounded = BigDecimal(value).round(MathContext(digits)).stripTrailingZeros()
        val size = abs(value)
        return if (size >= 1e15 || size < 1e-6) rounded.toString() else rounded.toPlainString()
    }

    fun render(tokens: List<MathToken>): RenderedSum {
        val display = StringBuilder()
        val spoken = StringBuilder()
        var i = 0
        while (i < tokens.size) {
            when (val token = tokens[i]) {
                is MathToken.Num -> {
                    val shown = if (token.text.startsWith(".")) "0${token.text}" else token.text
                    display.append(shown)
                    spoken.append(' ').append(shown)
                }
                is MathToken.Op -> {
                    val unary = i == 0 || (tokens[i - 1] as? MathToken.Op)?.let { it.symbol != ')' && it.symbol != '%' } == true
                    when (token.symbol) {
                        '+' -> if (unary) {
                            display.append('+')
                        } else {
                            display.append(" + ")
                            spoken.append(" plus")
                        }
                        '-' -> if (unary) {
                            display.append('-')
                            spoken.append(" minus")
                        } else {
                            display.append(" \u2212 ")
                            spoken.append(" minus")
                        }
                        '*' -> {
                            display.append(" \u00D7 ")
                            spoken.append(" times")
                        }
                        '/' -> {
                            display.append(" \u00F7 ")
                            spoken.append(" divided by")
                        }
                        '^' -> {
                            display.append('^')
                            spoken.append(" to the power of")
                        }
                        '(' -> {
                            display.append('(')
                            spoken.append(" open bracket")
                        }
                        ')' -> {
                            display.append(')')
                            spoken.append(" close bracket")
                        }
                        '%' -> {
                            val ofNext = (tokens.getOrNull(i + 1) as? MathToken.Op)?.symbol == '*'
                            if (ofNext) {
                                display.append("% of ")
                                spoken.append(" percent of")
                                i++ // the "*" that follows "percent of" is part of the phrase
                            } else {
                                display.append('%')
                                spoken.append(" percent")
                            }
                        }
                    }
                }
            }
            i++
        }
        return RenderedSum(
            display = display.toString().replace(Regex(" {2,}"), " ").trim(),
            spoken = spoken.toString().replace(Regex(" {2,}"), " ").trim(),
        )
    }

    private class ExpressionParser(private val tokens: List<MathToken>) {
        private var index = 0
        private var depth = 0

        fun hasMore() = index < tokens.size

        private fun peekOp(): Char? = (tokens.getOrNull(index) as? MathToken.Op)?.symbol

        fun parseExpression(): Double {
            var value = parseTerm()
            while (true) {
                when (peekOp()) {
                    '+' -> { index++; value += parseTerm() }
                    '-' -> { index++; value -= parseTerm() }
                    else -> return value
                }
            }
        }

        private fun parseTerm(): Double {
            var value = parseUnary()
            while (true) {
                when (peekOp()) {
                    '*' -> { index++; value *= parseUnary() }
                    '/' -> {
                        index++
                        val divisor = parseUnary()
                        if (divisor == 0.0) throw CalcException("I can't divide by zero.")
                        value /= divisor
                    }
                    else -> return value
                }
            }
        }

        private fun parseUnary(): Double = when (peekOp()) {
            '-' -> { index++; -parseUnary() }
            '+' -> { index++; parseUnary() }
            else -> parsePower()
        }

        // "^" binds tighter than unary minus and is right-associative: -2^2 is -4, 2^3^2 is 2^9.
        private fun parsePower(): Double {
            val base = parsePostfix()
            if (peekOp() == '^') {
                index++
                val exponent = parseUnary()
                if (base == 0.0 && exponent < 0) throw CalcException("I can't divide by zero.")
                return base.pow(exponent)
            }
            return base
        }

        private fun parsePostfix(): Double {
            var value = parsePrimary()
            while (peekOp() == '%') {
                index++
                val next = peekOp()
                val wholeSum = tokens.size == 2 // just "20 percent"
                if (!(next == '*' || next == ')' || (!hasMore() && wholeSum))) {
                    throw CalcException("I only understand percent as \"20 percent of 150\".")
                }
                value /= 100.0
            }
            return value
        }

        private fun parsePrimary(): Double {
            val token = tokens.getOrNull(index) ?: throw CalcException("That sum doesn't look complete.")
            if (token is MathToken.Num) {
                index++
                return token.value
            }
            if (token is MathToken.Op && token.symbol == '(') {
                if (++depth > 30) throw CalcException("That sum has too many brackets.")
                index++
                val value = parseExpression()
                if (peekOp() != ')') throw CalcException("A bracket isn't closed.")
                index++
                depth--
                return value
            }
            throw CalcException("That sum doesn't look complete.")
        }
    }
}
