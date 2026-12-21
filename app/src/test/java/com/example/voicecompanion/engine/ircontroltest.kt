package com.example.voicecompanion.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

private class FakeIrController(
    override var hasEmitter: Boolean = true,
    override var defaultBrand: String = "samsung",
) : IrController {
    val sent = mutableListOf<IrSignal>()
    var failReason: String? = null

    override fun transmit(signal: IrSignal): IrResult {
        if (!hasEmitter) return IrResult.NoEmitter
        failReason?.let { return IrResult.Failed(it) }
        sent += signal
        return IrResult.Sent
    }
}

class IrControlTest {
    private fun engineWith(ir: FakeIrController = FakeIrController()): Pair<CommandEngine, FakeIrController> {
        val engine = CommandEngine(
            clock = TestClock(),
            notes = FakeNoteStore(),
            timers = FakeTimerService(),
            settings = FakeSettings(),
            locale = Locale.US,
            ir = ir,
        )
        return engine to ir
    }

    @Test
    fun encodersProduceValidWaveforms() {
        val samsung = IrCodes.tvSignal("samsung", IrAction.POWER)!!
        assertEquals(38_000, samsung.frequencyHz)
        assertEquals(67, samsung.pattern.size)
        assertEquals(4500, samsung.pattern[0])
        assertEquals(4500, samsung.pattern[1])
        assertTrue(samsung.pattern.all { it > 0 })

        val lg = IrCodes.tvSignal("lg", IrAction.MUTE)!!
        assertEquals(38_000, lg.frequencyHz)
        assertEquals(67, lg.pattern.size)
        assertEquals(9000, lg.pattern[0])
        assertEquals(4500, lg.pattern[1])

        val sony = IrCodes.tvSignal("sony", IrAction.VOLUME_UP)!!
        assertEquals(40_000, sony.frequencyHz)
        assertEquals(78, sony.pattern.size)
        assertEquals(2400, sony.pattern[0])
        assertTrue(sony.pattern.all { it > 0 })
    }

    @Test
    fun parseRawValidatesBounds() {
        val ok = IrCodes.parseRaw(38_000, "9000, 4500, 560, 560")
        assertNotNull(ok)
        assertEquals(4, ok!!.pattern.size)
        assertNull(IrCodes.parseRaw(10_000, "9000,4500"))
        assertNull(IrCodes.parseRaw(38_000, "9000"))
        assertNull(IrCodes.parseRaw(38_000, "9000,-100"))
    }

    @Test
    fun checkIrReportsHardwarePresence() {
        val (readyEngine, _) = engineWith(FakeIrController(hasEmitter = true, defaultBrand = "lg"))
        val r1 = readyEngine.handle("check ir")
        assertEquals(Outcome.SUCCESS, r1.outcome)
        assertTrue(r1.text.contains("lg"))

        val (noIrEngine, _) = engineWith(FakeIrController(hasEmitter = false))
        val r2 = noIrEngine.handle("do I have an IR blaster")
        assertEquals(Outcome.FAILED, r2.outcome)
    }

    @Test
    fun tvBrandSwitchAndDirectCommandsWork() {
        val (engine, ir) = engineWith()

        val set = engine.handle("set tv brand to lg")
        assertEquals(Outcome.SUCCESS, set.outcome)
        assertEquals("lg", ir.defaultBrand)

        val power = engine.handle("turn off the tv")
        assertEquals(Outcome.SUCCESS, power.outcome)
        assertEquals(1, ir.sent.size)
        assertEquals(9000, ir.sent[0].pattern[0]) // LG uses NEC 9000us header

        val sonyOverride = engine.handle("sony tv volume up")
        assertEquals(Outcome.SUCCESS, sonyOverride.outcome)
        assertEquals(40_000, ir.sent[1].frequencyHz)
    }

    @Test
    fun muteTvDoesNotMuteVoiceReplies() {
        val settings = FakeSettings()
        val ir = FakeIrController()
        val engine = CommandEngine(
            clock = TestClock(),
            notes = FakeNoteStore(),
            timers = FakeTimerService(),
            settings = settings,
            locale = Locale.US,
            ir = ir,
        )
        val reply = engine.handle("mute tv")
        assertEquals(Outcome.SUCCESS, reply.outcome)
        assertTrue(settings.voiceReplies)
        assertEquals(1, ir.sent.size)
    }

    @Test
    fun rawIrCommandTransmitsAndRejectsBadInput() {
        val (engine, ir) = engineWith()
        val good = engine.handle("ir raw 38000 9000,4500,560,560")
        assertEquals(Outcome.SUCCESS, good.outcome)
        assertEquals(1, ir.sent.size)

        val bad = engine.handle("ir raw 1000 9000,4500")
        assertEquals(Outcome.FAILED, bad.outcome)
        assertEquals(1, ir.sent.size)
    }

    @Test
    fun xiaomiTvEncodingAndAliasesWork() {
        val power = IrCodes.tvSignal("mi", IrAction.POWER)!!
        assertEquals(36_000, power.frequencyHz)
        assertEquals(47, power.pattern.size)
        assertEquals(1000, power.pattern[0])
        assertEquals(580, power.pattern[1])
        assertTrue(power.pattern.all { it > 0 })

        val (engine, ir) = engineWith()
        val set = engine.handle("set tv brand to mi")
        assertEquals(Outcome.SUCCESS, set.outcome)
        assertEquals("xiaomi", ir.defaultBrand)

        val volUp = engine.handle("xiaomi tv volume up")
        assertEquals(Outcome.SUCCESS, volUp.outcome)
        assertEquals(36_000, ir.sent[0].frequencyHz)
    }
}