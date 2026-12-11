package m16.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The daughter box's firmware against the simulated ECU. The firmware's protocol engine
 * (box/firmware/lib/m16box, C++) is built for this machine and run as a program; its serial port
 * is wired to [SimEcu] and its Bluetooth frames are read with [BoxLink], so both ends of the link
 * and the ECU conversation are exercised together, in real time.
 *
 * Needs a C++ compiler. Without one these tests are skipped, not failed.
 */
class BoxFirmwareTest {
    companion object {
        private val firmwareDir: File? = listOf("../box/firmware", "box/firmware").map { File(it) }.firstOrNull { it.isDirectory }
        private var built: File? = null
        private var whyNot: String? = null

        @Synchronized
        private fun hostProgram(): File? {
            built?.let { return it }
            if (whyNot != null) return null
            val dir = firmwareDir ?: run { whyNot = "box/firmware not found"; return null }
            val out = File("build/boxhost").apply { mkdirs() }
            val exe = File(out, if (System.getProperty("os.name").startsWith("Windows")) "m16box-host.exe" else "m16box-host")
            for (cxx in listOf(System.getenv("CXX"), "c++", "g++", "clang++").filterNotNull()) {
                val ok = runCatching {
                    val p = ProcessBuilder(
                        cxx, "-std=c++17", "-O2", "-I", File(dir, "lib/m16box").path,
                        File(dir, "host/host_main.cpp").path, File(dir, "lib/m16box/m16_box.cpp").path, "-o", exe.path,
                    ).redirectErrorStream(true).start()
                    val log = p.inputStream.bufferedReader().readText()
                    if (p.waitFor() != 0) { whyNot = "$cxx failed:\n$log"; false } else true
                }.getOrDefault(false)
                if (ok) { built = exe.absoluteFile; whyNot = null; return built }
            }
            if (whyNot == null) whyNot = "no C++ compiler on the path"
            return null
        }

        private val ALLOWED_TESTS = ActuatorTest.entries.map { it.code }.toSet()

        /** Independent of the firmware's own list: what this box may ever put on the line. */
        fun mayBeSent(baud: Int, b: Int): Boolean = when {
            b == 0x8E || b == 0x8F -> false
            baud == 1200 -> b == 0x0F || b == 0xAA || b == 0xCC
            else -> b in 1..Var.LAST_VALID || b == 0xAA || b == 0xFF || b in ALLOWED_TESTS
        }
    }

    /** The firmware as a running program, with [sim] on its serial port and this object as the phone. */
    private inner class Rig(val sim: SimEcu, warmBoot: Boolean = false) : AutoCloseable {
        val frames = CopyOnWriteArrayList<BoxFrame>()
        val wire = CopyOnWriteArrayList<Pair<Int, Int>>()     // baud, byte: everything the box sent the ECU
        private val commands = ConcurrentLinkedQueue<ByteArray>()
        @Volatile private var quit = false
        private val proc: Process
        private val pump: Thread

        init {
            val exe = hostProgram()
            assumeTrue(exe != null, "box firmware not built: $whyNot")
            proc = ProcessBuilder(listOfNotNull(exe!!.path, if (warmBoot) "--boot=warm" else null))
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            pump = thread(isDaemon = true, name = "box-bridge") { runCatching { bridge() } }
        }

        private fun bridge() {
            val inp = DataInputStream(proc.inputStream.buffered())
            val out = proc.outputStream
            var baud = 1200
            while (true) {
                when (inp.readUnsignedByte().toChar()) {
                    'B' -> { baud = if (inp.readUnsignedByte() == 0) 1200 else 7812; sim.setBaud(baud) }
                    'W' -> { val b = inp.readUnsignedByte(); wire += baud to b; sim.write(byteArrayOf(b.toByte())) }
                    'R' -> {
                        val us = inp.readUnsignedByte() or (inp.readUnsignedByte() shl 8) or
                            (inp.readUnsignedByte() shl 16) or (inp.readUnsignedByte() shl 24)
                        val got = sim.read(1, maxOf(1, (us + 999) / 1000))
                        out.write(if (got.isEmpty()) byteArrayOf(0, 0) else byteArrayOf(1, got[0])); out.flush()
                    }
                    'P' -> sim.purge()
                    'N' -> {
                        val f = ByteArray(inp.readUnsignedByte()); inp.readFully(f)
                        assertTrue(f.size <= BoxLink.MAX_FRAME, "frame of ${f.size} bytes")
                        BoxLink.parse(f)?.let { frames += it } ?: fail("box sent a frame the app cannot read: ${f.hex()}")
                    }
                    'Q' -> {
                        val c = if (quit) null else commands.poll()
                        when {
                            quit -> out.write(0xFF)
                            c == null -> out.write(0)
                            else -> { out.write(c.size); out.write(c) }
                        }
                        out.flush()
                    }
                    else -> fail("bridge out of step")
                }
            }
        }

        fun send(command: ByteArray) { commands += command }

        fun awaitCommandsTaken(timeoutMs: Long) {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (commands.isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(commands.isEmpty(), "the box left ${commands.size} commands unread")
        }

        fun <T : Any> await(what: String, timeoutMs: Long = 6_000, from: Int = 0, find: (List<BoxFrame>) -> T?): T {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (System.nanoTime() < deadline) {
                find(frames.drop(from))?.let { return it }
                Thread.sleep(10)
            }
            fail("no $what within $timeoutMs ms. Last frames: ${frames.takeLast(6)}")
        }

        fun awaitPolling(timeoutMs: Long = 6_000, from: Int = 0): BoxFrame.Status =
            await("connection", timeoutMs, from) { fs -> fs.filterIsInstance<BoxFrame.Status>().lastOrNull { it.state == BoxState.POLLING } }

        fun live(from: Int = 0): List<LiveData> {
            val l = BoxLive()
            return frames.drop(from).mapNotNull {
                when (it) {
                    is BoxFrame.Vars -> { l.vars(it); null }
                    is BoxFrame.Sample -> l.sample(it)
                    else -> null
                }
            }
        }

        /** Stops the firmware and checks what it did to the line over its whole life. */
        override fun close() {
            quit = true
            if (!proc.waitFor(5, TimeUnit.SECONDS)) proc.destroyForcibly()
            pump.join(1000)
            val bad = wire.firstOrNull { !mayBeSent(it.first, it.second) }
            assertNull(bad, "the box sent ${bad?.second?.hex2()}h at ${bad?.first} baud")
            assertFalse(wire.any { it.second == 0x8E || it.second == 0x8F })
            if (proc.isAlive.not()) assertEquals(0, proc.exitValue(), "firmware exit code (3 = its own guard had to stop a byte)")
        }
    }

    private fun idlingSim(tickMs: Double = 0.0, scale: Double = 0.05) =
        SimEcu(lineEcho = true, testTimeScale = scale, tickMs = tickMs).also { it.engineRunning = true }

    @Test fun selfTestPasses() {
        val exe = hostProgram()
        assumeTrue(exe != null, "box firmware not built: $whyNot")
        val p = ProcessBuilder(exe!!.path, "--selftest").redirectErrorStream(true).start()
        val said = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), said)
    }

    @Test fun catchesTheKeyOnAnnouncementAndStreamsSamples() {
        val sim = idlingSim()
        sim.powerOn()                                   // box and ECU get power together
        Rig(sim).use { rig ->
            val st = rig.awaitPolling()
            assertEquals(listOf(0x55, 0xB0, 0x80, 0x80, 0x80, 0x85), st.wakeCode)
            assertFalse(st.wakeChecksumBad)
            assertTrue(st.hearsItself)
            assertEquals(BoxLink.PROTOCOL_VERSION, st.protocol)
            rig.await("samples") { fs -> fs.filterIsInstance<BoxFrame.Sample>().takeIf { it.size >= 40 } }
            val live = rig.live()
            assertTrue(live.size >= 40)
            for (d in live) {
                assertTrue(d.rpm in 1000..1200, "rpm ${d.rpm}")
                assertTrue(d.injectorMs in 2.2..2.4, "injector ${d.injectorMs}")
                assertTrue(d.batteryV in 13.5..14.2, "battery ${d.batteryV}")
                assertEquals(760, d.baroMmHg)
                assertTrue(d.engineTurning)
            }
            // nothing lost on the way, and time moves forward
            val samples = rig.frames.filterIsInstance<BoxFrame.Sample>()
            samples.zipWithNext { a, b -> assertEquals((a.seq + 1) and 0xFFFF, b.seq); assertTrue(b.boxMicros > a.boxMicros) }
            // the handshake went out once, in order, and nothing else at 1200 baud
            assertEquals(listOf(0x0F, 0xAA, 0xCC), rig.wire.filter { it.first == 1200 }.map { it.second })
        }
    }

    @Test fun connectsWithoutTheAnnouncementWhenItBootsTooLateToHearIt() {
        val sim = idlingSim()
        sim.powerOn()
        Thread.sleep(700)                               // the announcement has been and gone
        sim.purge()                                     // a real serial port does not keep what came before it was opened
        Rig(sim).use { rig ->
            val st = rig.awaitPolling()
            assertNull(st.wakeCode)
            assertFalse(st.wakeSeen)
            assertTrue(rig.live().isEmpty() || rig.live().all { it.rpm in 1000..1200 })
        }
    }

    @Test fun afterRestartingByItselfItFindsTheEcuStillInDiagnosticMode() {
        val sim = idlingSim()
        sim.powerOn()
        Thread.sleep(500)
        Ecu16M(sim).connect(3_000, {})                  // leaves the ECU in diagnostic mode, as the box would have
        Rig(sim, warmBoot = true).use { rig ->
            val st = rig.awaitPolling(2_000)
            assertTrue(st.warmBoot)
            assertTrue(rig.wire.none { it.first == 1200 }, "no handshake should have been needed")
        }
    }

    @Test fun readsPartNumberAndFaultsForThePhone() {
        val sim = idlingSim()
        sim.powerOn()
        Rig(sim).use { rig ->
            rig.awaitPolling()
            rig.send(BoxLink.readVars(7, (Var.PART_NO_FIRST..Var.PART_NO_LAST).toList()))
            val part = rig.await("part number") { fs ->
                fs.filterIsInstance<BoxFrame.Vars>().filter { it.tag == 7 }.takeIf { v -> v.isNotEmpty() && !v.last().more }
            }
            assertEquals(2, part.size)                  // eleven values: eight and three
            assertTrue(part[0].more)
            assertEquals("16M.B9 DEMO", part.flatMap { it.values }.map { it.second.toChar() }.joinToString(""))
            assertEquals((Var.PART_NO_FIRST..Var.PART_NO_LAST).toList(), part.flatMap { it.values }.map { it.first })

            rig.send(BoxLink.readVars(8, Faults.codes.toList()))
            val raw = rig.await("faults") { fs ->
                fs.filterIsInstance<BoxFrame.Vars>().filter { it.tag == 8 }.takeIf { v -> v.isNotEmpty() && !v.last().more }
            }.flatMap { it.values }.toMap()
            val report = Faults.report(raw)
            assertEquals(listOf("Air temperature sensor"), report.stored.map { it.name })
            assertTrue(report.current.isEmpty())
        }
    }

    @Test fun clearsStoredFaultsWithTheEngineStoppedAndCarriesOnPolling() {
        val sim = SimEcu(lineEcho = true, testTimeScale = 0.05)
        sim.powerOn()
        Rig(sim).use { rig ->
            rig.awaitPolling()
            assertEquals(0x10, sim.savedSensorErr)
            rig.send(BoxLink.runTest(ActuatorTest.CLEAR_ERRORS))
            val t = rig.await("test result", 10_000) { fs ->
                fs.filterIsInstance<BoxFrame.Test>().lastOrNull { it.phase != BoxTestPhase.RUNNING }
            }
            assertEquals(BoxTestPhase.PASSED, t.phase)
            assertEquals(0x84, t.code)
            assertEquals(0, sim.savedSensorErr)
            assertTrue(rig.frames.filterIsInstance<BoxFrame.Test>().any { it.phase == BoxTestPhase.RUNNING })
            val mark = rig.frames.size
            rig.await("samples after the test") { rig.frames.drop(mark).filterIsInstance<BoxFrame.Sample>().takeIf { it.size >= 5 } }
        }
    }

    @Test fun aRunningTestCanBeCancelled() {
        val sim = SimEcu(lineEcho = true, testTimeScale = 0.2)      // the pump test lasts six seconds
        sim.powerOn()
        Rig(sim).use { rig ->
            rig.awaitPolling()
            rig.send(BoxLink.runTest(ActuatorTest.FUEL_PUMP))
            rig.await("test start") { fs -> fs.filterIsInstance<BoxFrame.Test>().firstOrNull { it.phase == BoxTestPhase.RUNNING } }
            Thread.sleep(300)
            rig.send(BoxLink.cancelTest())
            val t = rig.await("cancel", 4_000) { fs -> fs.filterIsInstance<BoxFrame.Test>().firstOrNull { it.phase != BoxTestPhase.RUNNING } }
            assertEquals(BoxTestPhase.CANCELLED, t.phase)
            rig.awaitPolling(6_000, from = rig.frames.indexOf(t))
        }
    }

    @Test fun doesNotAskForTestModeWhileTheEngineIsTurning() {
        val sim = idlingSim()
        sim.powerOn()
        Rig(sim).use { rig ->
            rig.awaitPolling()
            rig.send(BoxLink.runTest(ActuatorTest.COIL_1))
            val t = rig.await("refusal") { fs -> fs.filterIsInstance<BoxFrame.Test>().firstOrNull() }
            assertEquals(BoxTestPhase.ENGINE_TURNING, t.phase)
            Thread.sleep(200)
            assertTrue(rig.wire.none { it.first == 7812 && it.second == 0xAA }, "AAh must not go out with the engine turning")
        }
    }

    @Test fun refusesTheResetCodesAndEveryOtherUnlistedTest() {
        val sim = SimEcu(lineEcho = true, testTimeScale = 0.05)
        sim.powerOn()
        Rig(sim).use { rig ->
            rig.awaitPolling()
            val unlisted = listOf(0x8E, 0x8F, 0x85, 0x88, 0x8D, 0x90, 0x00, 0x7F, 0xAA, 0xFF)
            for (code in unlisted) rig.send(byteArrayOf(0x12, code.toByte()))
            val naks = rig.await("refusals") { fs -> fs.filterIsInstance<BoxFrame.Nak>().takeIf { it.size >= unlisted.size } }
            assertEquals(unlisted, naks.map { it.arg })
            assertTrue(naks.all { it.reason == BoxNak.NOT_ALLOWED && it.command == 0x12 })
            assertTrue(rig.frames.none { it is BoxFrame.Test }, "no test should have started")
            assertTrue(rig.wire.none { it.first == 7812 && it.second == 0xAA }, "test mode should never have been asked for")
            // a variable read cannot smuggle one through either
            rig.send(byteArrayOf(0x11, 0x09, 0x01, 0x8E.toByte()))
            rig.await("refusal of the read") { fs -> fs.filterIsInstance<BoxFrame.Nak>().firstOrNull { it.command == 0x11 } }
        }                                               // close() checks every byte that reached the line
    }

    @Test fun nothingAPhoneSendsPutsAForbiddenByteOnTheLine() {
        val sim = SimEcu(lineEcho = true, testTimeScale = 0.01)
        sim.powerOn()
        Rig(sim).use { rig ->
            rig.awaitPolling()
            val rnd = Random(1996)
            val unlisted = (0x80..0x8F).filter { it !in ALLOWED_TESTS }
            repeat(160) {
                val f = when (rnd.nextInt(8)) {
                    0 -> byteArrayOf(0x12, (0x80 + rnd.nextInt(16)).toByte())      // some of these are real tests and run
                    1, 2 -> byteArrayOf(0x12, unlisted.random(rnd).toByte())
                    3 -> byteArrayOf(0x12, rnd.nextInt(256).toByte())
                    4 -> byteArrayOf(0x11, rnd.nextInt(256).toByte()) + rnd.nextBytes(1 + rnd.nextInt(18))
                    5 -> byteArrayOf(0x13)
                    else -> rnd.nextBytes(1 + rnd.nextInt(20))
                }
                rig.send(f)
            }
            rig.awaitCommandsTaken(90_000)
            Thread.sleep(2_500)
            val naks = rig.frames.filterIsInstance<BoxFrame.Nak>()
            assertTrue(naks.count { it.reason == BoxNak.NOT_ALLOWED } > 40, "${naks.size} refusals")
            assertTrue(naks.any { it.arg == 0x8E } && naks.any { it.arg == 0x8F })
            assertTrue(rig.frames.filterIsInstance<BoxFrame.Test>().any { it.phase == BoxTestPhase.PASSED }, "some listed tests should have run")
        }
    }

    @Test fun findsTheEcuAgainAfterItLosesPower() {
        val sim = idlingSim()
        sim.powerOn()
        Rig(sim).use { rig ->
            rig.awaitPolling()
            rig.await("samples") { fs -> fs.filterIsInstance<BoxFrame.Sample>().takeIf { it.size >= 10 } }
            sim.powerOff()
            val lost = rig.await("loss") { fs -> fs.filterIsInstance<BoxFrame.Status>().firstOrNull { it.state == BoxState.LOST } }
            val mark = rig.frames.indexOf(lost)
            Thread.sleep(400)
            sim.powerOn()
            val back = rig.awaitPolling(12_000, from = mark)
            assertEquals(2, back.connects)
            rig.await("samples after reconnecting") {
                rig.frames.drop(rig.frames.indexOf(back)).filterIsInstance<BoxFrame.Sample>().takeIf { it.size >= 10 }
            }
            assertTrue(rig.live(mark).all { it.rpm in 1000..1200 })
        }
    }

    @Test fun reportsALineItCannotHearItselfOn() {
        val sim = SimEcu(lineEcho = false)              // as with no 12 V at the line driver
        sim.powerOn()
        Rig(sim).use { rig ->
            val st = rig.await("line fault", 8_000) { fs -> fs.filterIsInstance<BoxFrame.Status>().firstOrNull { it.state == BoxState.LINE_FAULT } }
            assertFalse(st.hearsItself)
            assertTrue(rig.frames.none { it is BoxFrame.Sample })
        }
    }

    @Test fun keepsStepWithTheEcusTick() {
        val sim = idlingSim(tickMs = 4.096)
        sim.powerOn()
        Rig(sim).use { rig ->
            rig.awaitPolling()
            val stats = rig.await("timing report", 12_000) { fs -> fs.filterIsInstance<BoxFrame.Stats>().firstOrNull() }
            // One request per tick. A second tick now and then is this test machine's scheduling, not the firmware.
            assertTrue(stats.meanPeriodUs in 4_000..5_300, "mean ${stats.meanPeriodUs} us per request")
            assertEquals(0, stats.timeouts)
            assertEquals(0, stats.framesDropped)
            val samples = rig.frames.filterIsInstance<BoxFrame.Sample>()
            val clock = BoxClock()
            val seconds = samples.map { clock.seconds(it.boxMicros) }
            val rate = (samples.size - 1) / (seconds.last() - seconds.first())
            println("Box against the ticking simulator: ${stats.meanPeriodUs} us a request (max ${stats.maxPeriodUs}), %.1f samples a second".format(rate))
            assertTrue(rate in 23.0..31.0, "%.1f samples a second".format(rate))
        }
    }

    @Test fun boxClockCarriesOnAcrossAWrap() {
        val c = BoxClock()
        assertEquals(0.0, c.seconds(0xFFFF_0000L), 1e-9)
        assertEquals(0.032768, c.seconds(0xFFFF_8000L), 1e-9)
        assertEquals(0.065536 + 0.001, c.seconds(1_000L), 1e-9)
        assertEquals(0.065536 + 1.0, c.seconds(1_000_000L), 1e-9)
    }

    @Test fun commandsAreBuiltAsTheBoxExpects() {
        assertEquals("10", BoxLink.hello().hex())
        assertEquals("11 05 0A 08", BoxLink.readVars(5, listOf(Var.BATTERY, Var.WATER_TEMP)).hex())
        assertEquals("12 84", BoxLink.runTest(ActuatorTest.CLEAR_ERRORS).hex())
        assertEquals("13", BoxLink.cancelTest().hex())
        assertTrue(ActuatorTest.entries.none { it.code == 0x8E || it.code == 0x8F })
        assertNotNull(BoxLink.parse(byteArrayOf(0x06, 0x12, 0x8E.toByte(), 0x01)))
        assertNull(BoxLink.parse(byteArrayOf(0x01, 0x00)))          // cut short
        assertNull(BoxLink.parse(byteArrayOf(0x7F)))                // unknown
    }
}
