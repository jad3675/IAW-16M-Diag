package m16.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [BoxSession], the app's view of the daughter box, against the real firmware and the simulated ECU. */
class BoxSessionTest {
    private fun rig(
        sim: SimEcu, analog: (() -> Pair<Int?, Int?>)? = null, cal: List<WidebandCal?> = listOf(null, null),
        log: (String) -> Unit = {}, use: (SimBox, BoxSession) -> Unit,
    ) {
        assumeTrue(SimBox.program() != null, "box firmware not built: ${SimBox.whyNot}")
        sim.powerOn()
        val box = SimBox(sim, analog = analog)
        try {
            val session = BoxSession(box, log, { cal })
            session.connect(8_000, {})
            use(box, session)
        } finally {
            assertEquals(0, box.stop(), "firmware exit code")
            assertNull(box.lineFault())
            assertTrue(box.unread.isEmpty(), "frames the app could not read: ${box.unread}")
        }
    }

    private fun idling() = SimEcu(lineEcho = true, testTimeScale = 0.05).also { it.engineRunning = true }
    private fun stopped() = SimEcu(lineEcho = true, testTimeScale = 0.05)

    @Test fun givesTheSameReadingsAsTheCable() {
        rig(idling()) { _, s ->
            assertEquals("55 B0 80 80 80 85", s.wakeCode!!.hex())
            assertEquals(true, s.echo)
            val got = List(60) { s.next() }
            for (x in got) {
                val d = x.data
                assertTrue(d.rpm in 1000..1200, "rpm ${d.rpm}")
                assertTrue(d.injectorMs in 2.2..2.4)
                assertTrue(d.batteryV in 13.5..14.2)
                assertTrue(d.waterTempC in 20..90)
                assertEquals(760, d.baroMmHg); assertEquals(234, d.baroRaw)
                assertTrue(d.engineTurning)
                assertNull(d.lambda1); assertNull(d.wb1Volts)
            }
            // on this machine's clock, in order, and at the box's pace, not the radio's
            got.zipWithNext { a, b -> assertTrue(b.atNanos > a.atNanos) }
            assertTrue(System.nanoTime() - got.last().atNanos in 0..2_000_000_000L)
            val rate = (got.size - 1) / ((got.last().atNanos - got.first().atNanos) / 1e9)
            assertTrue(rate in 15.0..60.0, "%.1f samples a second".format(rate))
            assertEquals("16M.B9 DEMO", s.readPartNumber())
            assertEquals(listOf("Air temperature sensor"), s.readFaults().stored.map { it.name })
            assertTrue(s.stillConnected())
        }
    }

    @Test fun matchesTheCableSessionOnTheSameSimulatedEcu() {
        val sim = idling()
        sim.powerOn()
        Thread.sleep(500)
        val cable = CableSession(sim)
        cable.connect(3_000, {})
        val c = cable.next().data
        assertTrue(c.rpm in 1000..1200)
        assertEquals("16M.B9 DEMO", cable.readPartNumber())
        assertEquals(false, cable.detectScrewReadout())
    }

    @Test fun clearsFaultsThroughTheBox() {
        val sim = stopped()
        rig(sim) { _, s ->
            val said = ArrayList<String>()
            assertEquals(TestOutcome.PASSED, s.runTest(ActuatorTest.CLEAR_ERRORS, { said += it }, { false }))
            assertTrue(said.any { it.endsWith("running") }, said.toString())
            assertEquals(0, sim.savedSensorErr)
            assertTrue(s.stillConnected())
            assertTrue(s.readFaults().stored.isEmpty())
            assertEquals(0, s.next().data.rpm)
        }
    }

    @Test fun aTestCanBeCancelledThroughTheBox() {
        val sim = SimEcu(lineEcho = true, testTimeScale = 0.2)
        rig(sim) { _, s ->
            val t0 = System.nanoTime()
            val outcome = s.runTest(ActuatorTest.FUEL_PUMP, {}, { System.nanoTime() - t0 > 600_000_000L })
            assertEquals(TestOutcome.CANCELLED, outcome)
            assertNotNull(s.next())
        }
    }

    @Test fun saysWhyATestWasNotRunWithTheEngineTurning() {
        rig(idling()) { _, s ->
            val e = assertFailsWith<EcuException> { s.runTest(ActuatorTest.COIL_1, {}, { false }) }
            assertTrue(e.message!!.contains("engine is turning"), e.message)
            assertNotNull(s.next())
        }
    }

    @Test fun reportsLossAndComesBack() {
        val sim = idling()
        rig(sim) { _, s ->
            repeat(10) { s.next() }
            sim.powerOff()
            assertFailsWith<EcuException> { repeat(400) { s.next() } }
            Thread.sleep(300)
            sim.powerOn()
            val said = ArrayList<String>()
            s.connect(15_000, { said += it })
            assertEquals("Connected", said.last())
            assertTrue(s.next().data.rpm in 1000..1200)
        }
    }

    /** A link that can be made to drop, as Bluetooth does when the phone walks off. */
    private class Flaky(private val under: BoxChannel) : BoxChannel by under {
        @Volatile var down = false
        override fun receive(timeoutMs: Long): ByteArray? {
            if (down) throw LinkLostException("The Bluetooth link to the box dropped")
            return under.receive(timeoutMs)
        }
        override fun close() {}
    }

    @Test fun aDroppedRadioLinkIsMadeAgainAndTheSessionCarriesOn() {
        assumeTrue(SimBox.program() != null, "box firmware not built: ${SimBox.whyNot}")
        val sim = idling()
        sim.powerOn()
        val box = SimBox(sim)
        try {
            val link = Flaky(box)
            var reopened = 0
            val s = BoxSession(link, reopen = { _, _ ->
                reopened++
                if (reopened < 3) throw EcuException("No daughter box found")      // out of range for a while
                link.down = false
                link
            })
            s.connect(8_000, {})
            repeat(20) { s.next() }
            link.down = true
            assertFailsWith<EcuException> { repeat(700) { s.next() } }
            assertTrue(!s.stillConnected())
            val said = ArrayList<String>()
            s.connect(15_000, { said += it })
            assertEquals("Looking for the box again", said.first())
            assertEquals("Connected", said.last())
            assertEquals(3, reopened)
            assertEquals(1, s.linkDrops)
            val after = List(20) { s.next() }
            assertTrue(after.all { it.data.rpm in 1000..1200 })
            after.zipWithNext { a, b -> assertTrue(b.atNanos > a.atNanos) }
            // with no way to make the link again, a drop ends it, and says what happened
            val plain = BoxSession(link)
            link.down = true
            assertFailsWith<LinkLostException> { plain.connect(2_000, {}) }
        } finally {
            box.stop()
        }
    }

    @Test fun aBoxThatHasNotBeenSetUpShowsReadingsAndTakesNoCommands() {
        assumeTrue(SimBox.program() != null, "box firmware not built: ${SimBox.whyNot}")
        val sim = stopped()
        sim.powerOn()
        val box = SimBox(sim, analog = { 2500 to null }, notSetUp = true)
        try {
            val lines = ArrayList<String>()
            val s = BoxSession(box, { lines += it }, { listOf(WidebandCal.AEM_X, null) })
            s.connect(8_000, {})
            assertTrue(lines.any { it.contains("has not been set up") }, lines.toString())
            assertEquals(false, box.frames.filterIsInstance<BoxFrame.Status>().last().setUp)
            // reading still works
            assertEquals(0, s.next().data.rpm)
            assertEquals("16M.B9 DEMO", s.readPartNumber())
            assertEquals(1, s.readFaults().stored.size)
            // a test does not, and says what to do about it
            val e = assertFailsWith<EcuException> { s.runTest(ActuatorTest.CLEAR_ERRORS, {}, { false }) }
            assertEquals(BoxLink.HOW_TO_SET_UP, e.message)
            assertEquals(0x10, sim.savedSensorErr)
            assertTrue(box.wire.none { it.first == 7812 && it.second == 0xAA }, "test mode must not be asked for")
            // nor does a calibration: none was sent on connecting, and one sent now is refused
            assertTrue(box.frames.filterIsInstance<BoxFrame.Calibration>().all { c -> c.channels.all { ch -> ch.all { it == 0 } } })
            box.send(BoxLink.setCal(0, WidebandCal.AEM_X))
            val deadline = System.currentTimeMillis() + 3_000
            while (box.frames.none { it is BoxFrame.Nak && it.command == 0x14 } && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(BoxNak.NOT_SET_UP, box.frames.filterIsInstance<BoxFrame.Nak>().last { it.command == 0x14 }.reason)
            assertNotNull(s.next())
        } finally {
            assertEquals(0, box.stop())
            assertNull(box.lineFault())
        }
    }

    @Test fun readsTheMixtureScrewThroughTheBox() {
        val sim = idling()
        sim.screwPatch = true; sim.screw = 0x60; sim.screwAtKeyOn = 0x60
        rig(sim) { _, s ->
            assertTrue(s.detectScrewReadout())
            assertTrue(s.screwReadout)
            assertEquals(0x60, s.readScrew()!!.position)
            repeat(3) { s.next() }
            assertEquals(0x60, s.next().data.screw)
        }
    }

    @Test fun readsTheCoilsThroughTheBox() {
        val sim = idling()
        sim.coilPatch = true
        rig(sim) { box, s ->
            assertTrue(s.detectExtensions())
            assertTrue(s.coilReadout)
            assertEquals(listOf(3120, 3280), s.readCoils()!!.dwellUs)
            repeat(3) { s.next() }
            assertEquals(listOf(2420, 2660), s.next().data.coils!!.chargeUs)
            // the box put nothing on the line it should not have
            assertTrue(box.wire.all { (baud, b) -> SimBox.mayBeSent(baud, b) })
        }
    }

    @Test fun putsLambdaOnEachSampleFromTheCalibrationInUse() {
        var v2: Int? = 300
        val lines = ArrayList<String>()
        rig(idling(), analog = { 2500 to v2 }, cal = listOf(WidebandCal.AEM_X, WidebandCal.INNOVATE), log = { lines += it }) { box, s ->
            val d = (1..20).map { s.next().data }.last()
            assertEquals(2.5, d.wb1Volts); assertEquals(0.3, d.wb2Volts)
            assertEquals(0.904, d.lambda1!!, 0.001)
            assertEquals(0.5 + 0.3 * (22.39 / 14.7 - 0.5) / 5.0, d.lambda2!!, 0.001)
            assertTrue(lines.any { it.startsWith("Wideband 1: AEM") }, lines.toString())
            // the box was told the same calibration
            val cal = box.frames.filterIsInstance<BoxFrame.Calibration>().last()
            assertEquals(listOf(500, 580, 4500, 1228), cal.channels[0])
            assertEquals(listOf(0, 500, 5000, 1523), cal.channels[1])
            // a channel that stops reporting drops out of the samples
            v2 = null
            repeat(40) { s.next() }
            val later = s.next().data
            assertNull(later.wb2Volts); assertNull(later.lambda2)
            assertEquals(2.5, later.wb1Volts)
            // and the log row carries all four columns
            val row = CsvLog.row(1.0, d, PhoneData()).split(",")
            assertEquals(CsvLog.HEADER.split(",").size, row.size)
            val at = CsvLog.HEADER.split(",").indexOf("lambda_1")
            assertEquals(listOf("0.904", "0.561", "2.500", "0.300"), row.subList(at, at + 4))
        }
    }
}
