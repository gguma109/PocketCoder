package com.pocketcoder.remote

import android.view.KeyEvent
import com.pocketcoder.protocol.*
import org.junit.Assert.*
import org.junit.Test

class AdaptiveVideoTest {
    /** Sends 60 packets a second; [linkMbps] below the stream rate makes each packet later than the one before. */
    private class Sim(val control: AdaptiveBitrate) {
        var sent = 0L; var free = 0L
        fun run(seconds: Int, linkMbps: Double, streamMbps: Double = control.current.toDouble()): Boolean {
            repeat(seconds * 60) {
                sent += 16_667
                val bytes = (streamMbps * 16_667 / 8).toInt()
                free = maxOf(free, sent) + (bytes * 8 / linkMbps).toLong()
                if (control.packet(free, sent, bytes)) { free = 0; return true }
            }
            return false
        }
    }
    @Test fun staysAtTheCapOnAFastLinkAndIgnoresClockDifferences() {
        val control = AdaptiveBitrate(40); control.begin()
        assertFalse(Sim(control).apply { sent = 9_000_000_000 }.run(60, 200.0))
        assertEquals(40, control.current)
    }
    @Test fun dropsBelowTheMeasuredLinkRateAndClimbsBackLater() {
        val control = AdaptiveBitrate(40); val sim = Sim(control); control.begin()
        assertTrue(sim.run(10, 13.0))
        assertEquals(10, control.current)
        control.begin()
        assertFalse("Must not retry immediately", sim.run(15, 100.0))
        assertTrue(sim.run(10, 100.0))
        assertEquals(15, control.current)
    }
    @Test fun failedClimbWaitsLongerBeforeTheNextOne() {
        val control = AdaptiveBitrate(15); val sim = Sim(control); control.begin()
        assertTrue(sim.run(10, 12.0, 15.0)); assertEquals(6, control.current)
        control.begin(); assertTrue(sim.run(25, 100.0)); assertEquals(10, control.current)
        control.begin(); assertTrue(sim.run(10, 8.0)); assertEquals(6, control.current)
        control.begin(); assertFalse(sim.run(35, 100.0)); assertTrue(sim.run(10, 100.0))
    }
    @Test fun aShortRadioHiccupAndAnIdleDesktopChangeNothing() {
        val control = AdaptiveBitrate(40); control.begin(); var t = 0L
        repeat(300) { t += 16_667; assertFalse(control.packet(t, t, 50_000)) }
        // One second without data, then the backlog arrives within 200 ms.
        repeat(60) { assertFalse(control.packet(t + 1_000_000 + it * 3_333, t + it * 16_667, 50_000)) }
        assertEquals(40, control.current)
        control.failed(t); assertEquals(25, control.current)
        control.begin(); control.failed(t); assertEquals("Retries while offline must not keep lowering", 25, control.current)
        repeat(60 * 60) { t += 16_667; assertFalse(control.packet(t, t, 200)) }
        assertEquals(25, control.current)
    }
    @Test fun hevcUnitsSplitOnDelimitersAndExposeKeyframes() {
        fun nal(type: Int) = byteArrayOf((type shl 1).toByte(), 1, 7)
        val wire = listOf(35, 32, 33, 34, 19, 35, 1, 35, 1).fold(byteArrayOf()) { all, type -> all + annexB(nal(type)) }
        val reader = AccessUnitReader(wire.inputStream(), VideoCodec.HEVC)
        val first = reader.next()!!; val second = reader.next()!!
        assertEquals(listOf(35, 32, 33, 34, 19), nalUnits(first).map { VideoCodec.HEVC.type(it) })
        assertTrue(VideoCodec.HEVC.isKeyframe(first)); assertFalse(VideoCodec.HEVC.isKeyframe(second))
        assertNotNull(reader.next()); assertNull(reader.next())
    }
    @Test fun physicalKeysReachThePcAndAreNeverLeftDown() {
        val sent = mutableListOf<String>(); val keys = HardwareKeys { type, vk -> sent += "$type $vk" }
        assertTrue(keys.handle(KeyEvent.KEYCODE_CTRL_LEFT, true, true))
        assertTrue(keys.handle(KeyEvent.KEYCODE_C, true, true))
        assertTrue("Release must follow even after focus moved to the phone", keys.handle(KeyEvent.KEYCODE_C, false, false))
        keys.releaseAll(); keys.releaseAll()
        assertEquals(listOf("keydown 162", "keydown 67", "keyup 67", "keyup 162"), sent)
        assertFalse(keys.handle(KeyEvent.KEYCODE_A, true, false)); assertFalse(keys.handle(KeyEvent.KEYCODE_A, false, true))
        assertFalse("Phone navigation stays on the phone", keys.handle(KeyEvent.KEYCODE_BACK, true, true))
        assertFalse(keys.handle(KeyEvent.KEYCODE_VOLUME_UP, true, true))
        assertEquals(21, windowsVirtualKey(KeyEvent.KEYCODE_ALT_RIGHT))
    }
    @Test fun diagnosticsRotateAndHideAddresses() {
        val folder = java.nio.file.Files.createTempDirectory("log").toFile()
        try {
            val log = DiagnosticLog(folder, 2000)
            repeat(200) { log.write("lost 100.64.0.1:8765 number $it") }
            val text = log.recent()
            assertTrue(text.contains("number 199")); assertFalse(text.contains("100.64"))
            assertTrue(folder.listFiles()!!.size == 2 && folder.listFiles()!!.all { it.length() < 2200 })
        } finally { folder.deleteRecursively() }
    }
}
