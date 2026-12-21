package com.example.voicecompanion.engine

import java.util.Locale

/** Standard TV remote actions supported by built-in IR presets. */
enum class IrAction(val spoken: String) {
    POWER("power"),
    VOLUME_UP("volume up"),
    VOLUME_DOWN("volume down"),
    MUTE("mute"),
    CHANNEL_UP("channel up"),
    CHANNEL_DOWN("channel down"),
    INPUT("input"),
}

/**
 * Pure-Kotlin IR waveform encoders and built-in TV remote presets.
 * shortcut: built-in presets cover Samsung, LG, Sony, and Xiaomi/Mi TVs only; use "ir raw" or add brands here when needed.
 */
object IrCodes {
    val supportedBrands: List<String> = listOf("samsung", "lg", "sony", "xiaomi")

    private val samsungTv: Map<IrAction, Long> = mapOf(
        IrAction.POWER to 0xE0E040BFL,
        IrAction.VOLUME_UP to 0xE0E0E01FL,
        IrAction.VOLUME_DOWN to 0xE0E0D02FL,
        IrAction.MUTE to 0xE0E0F00FL,
        IrAction.CHANNEL_UP to 0xE0E048B7L,
        IrAction.CHANNEL_DOWN to 0xE0E008F7L,
        IrAction.INPUT to 0xE0E0807FL,
    )

    private val lgTv: Map<IrAction, Long> = mapOf(
        IrAction.POWER to 0x20DF10EFL,
        IrAction.VOLUME_UP to 0x20DF40BFL,
        IrAction.VOLUME_DOWN to 0x20DFC03FL,
        IrAction.MUTE to 0x20DF906FL,
        IrAction.CHANNEL_UP to 0x20DF00FFL,
        IrAction.CHANNEL_DOWN to 0x20DF807FL,
        IrAction.INPUT to 0x20DFD02FL,
    )

    private val sonyTv: Map<IrAction, Int> = mapOf(
        IrAction.POWER to 0x15,
        IrAction.VOLUME_UP to 0x12,
        IrAction.VOLUME_DOWN to 0x13,
        IrAction.MUTE to 0x14,
        IrAction.CHANNEL_UP to 0x10,
        IrAction.CHANNEL_DOWN to 0x11,
        IrAction.INPUT to 0x25,
    )

    // Xiaomi / Mi TV uses 36 kHz 20-bit RC-MM (device 0x86 for most keys, 0x3C for Power).
    private val xiaomiTv: Map<IrAction, Pair<Int, Int>> = mapOf(
        IrAction.POWER to (0x3C to 0xCC),
        IrAction.VOLUME_UP to (0x86 to 0x0E),
        IrAction.VOLUME_DOWN to (0x86 to 0x0F),
        IrAction.MUTE to (0x86 to 0xA1),
        IrAction.CHANNEL_UP to (0x86 to 0x30),
        IrAction.CHANNEL_DOWN to (0x86 to 0x33),
        IrAction.INPUT to (0x86 to 0x01),
    )

    fun normalizeBrand(raw: String): String? = when (raw.trim().lowercase(Locale.ROOT)) {
        "samsung" -> "samsung"
        "lg" -> "lg"
        "sony" -> "sony"
        "xiaomi", "xiomi", "mi", "redmi" -> "xiaomi"
        else -> null
    }

    fun tvSignal(brand: String, action: IrAction): IrSignal? = when (normalizeBrand(brand)) {
        "samsung" -> samsungTv[action]?.let { encodeSamsung32(it) }
        "lg" -> lgTv[action]?.let { encodeNec32(it) }
        "sony" -> sonyTv[action]?.let { encodeSony12(it) }
        "xiaomi" -> xiaomiTv[action]?.let { (d, f) -> encodeXiaomi(d, f) }
        else -> null
    }

    /** Standard 32-bit NEC frame at 38 kHz (MSB-first hex code such as 0x20DF10EF). */
    fun encodeNec32(code: Long): IrSignal = encode32BitFrame(
        frequencyHz = 38_000,
        headerMark = 9000,
        headerSpace = 4500,
        code = code,
    )

    /** Standard Samsung32 frame at 38 kHz (MSB-first hex code such as 0xE0E040BF). */
    fun encodeSamsung32(code: Long): IrSignal = encode32BitFrame(
        frequencyHz = 38_000,
        headerMark = 4500,
        headerSpace = 4500,
        code = code,
    )

    private fun encode32BitFrame(frequencyHz: Int, headerMark: Int, headerSpace: Int, code: Long): IrSignal {
        val pulses = IntArray(67)
        pulses[0] = headerMark
        pulses[1] = headerSpace
        var idx = 2
        for (bit in 31 downTo 0) {
            val one = ((code ushr bit) and 1L) == 1L
            pulses[idx++] = 560
            pulses[idx++] = if (one) 1690 else 560
        }
        pulses[idx] = 560
        return IrSignal(frequencyHz, pulses)
    }

    /** Sony SIRC 12-bit frame at 40 kHz, repeated 3 times (required by Sony TVs). */
    fun encodeSony12(command: Int, address: Int = 1): IrSignal {
        val bits12 = (command and 0x7F) or ((address and 0x1F) shl 7)
        val out = ArrayList<Int>(3 * 26)
        repeat(3) { frame ->
            out += 2400
            out += 600
            for (bit in 0 until 12) {
                val one = ((bits12 ushr bit) and 1) == 1
                out += if (one) 1200 else 600
                out += if (bit == 11 && frame < 2) 25_000 else 600
            }
        }
        return IrSignal(40_000, out.toIntArray())
    }

    /**
     * Xiaomi / Mi TV 20-bit RC-MM frame at 36 kHz:
     * header 1000us/-580us, then 10 MSB-first dibits (D:8, F:8, C:4) with 290us unit, trailing 580us mark.
     */
    fun encodeXiaomi(device: Int, function: Int): IrSignal {
        val d = device and 0xFF
        val f = function and 0xFF
        val checksum = ((d ushr 4) xor (d and 0x0F) xor (f ushr 4) xor (f and 0x0F)) and 0x0F
        val payload20 = (d shl 12) or (f shl 4) or checksum
        val unit = 290
        val out = ArrayList<Int>(47)
        repeat(2) { frame ->
            out += 1000
            out += 2 * unit
            for (shift in 18 downTo 0 step 2) {
                val dibit = (payload20 ushr shift) and 0x03
                out += 2 * unit
                out += (dibit + 2) * unit
            }
            out += 2 * unit
            if (frame == 0) out += 12_000
        }
        return IrSignal(36_000, out.toIntArray())
    }

    /** Parses a raw carrier frequency and comma/space-separated microsecond pulse list. */
    fun parseRaw(frequencyHz: Int, rawPattern: String): IrSignal? {
        if (frequencyHz !in 20_000..60_000) return null
        val parts = rawPattern.trim().split(Regex("[,\\s]+")).filter { it.isNotEmpty() }
        if (parts.size < 2 || parts.size > 512) return null
        val pulses = IntArray(parts.size)
        for (i in parts.indices) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 1..500_000) return null
            pulses[i] = v
        }
        return IrSignal(frequencyHz, pulses)
    }
}