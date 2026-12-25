package m16.core

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EcuTest {
    private fun connected(echo: Boolean, running: Boolean = false, scale: Double = 0.05): Pair<SimEcu, Ecu16M> {
        val sim = SimEcu(lineEcho = echo, testTimeScale = scale)
        sim.powerOn()
        sim.engineRunning = running
        Thread.sleep(500)
        val ecu = Ecu16M(sim)
        ecu.connect(3_000, {})
        return sim to ecu
    }

    @Test fun scaling() {
        assertEquals(1000, Scale.rpm(15_000))
        assertEquals(0, Scale.rpm(0xFFFF))
        assertEquals(0, Scale.rpm(0))
        assertEquals(2.3, Scale.injectorMs(1150), 1e-9)
        assertEquals(23, Scale.temp(78))
        assertEquals(12.5, Scale.battery(200), 1e-9)
        assertEquals(760, Scale.baro(234))
        assertEquals(737, Scale.baro(227))
        assertEquals(73, Scale.cToF(23))
    }

    @Test fun connectsToIdleEcuWithEcho() {
        val (_, ecu) = connected(echo = true)
        assertTrue(ecu.echo)
        assertEquals(12.5, Scale.battery(ecu.readVar(Var.BATTERY)), 0.07)
    }

    @Test fun connectsToIdleEcuWithoutEcho() {
        val (_, ecu) = connected(echo = false)
        assertFalse(ecu.echo)
        assertEquals(22, Scale.temp(ecu.readVar(Var.WATER_TEMP)))
    }

    @Test fun waitsForKeyOnAndReadsWakeCode() {
        val sim = SimEcu(lineEcho = true)
        val ecu = Ecu16M(sim)
        val msgs = ArrayList<String>()
        thread { Thread.sleep(3000); sim.powerOn() }
        ecu.connect(12_000, { msgs += it })
        assertEquals("55 B0 80 80 80 85", ecu.wakeCode!!.hex())
        assertTrue(msgs.any { it.contains("ignition") })
        assertEquals(760, ecu.readLive().baroMmHg)
    }

    @Test fun failsCleanlyWithNothingOnTheLine() {
        val sim = SimEcu(lineEcho = true)
        assertFailsWith<EcuException> { Ecu16M(sim).connect(2_500, {}) }
    }

    @Test fun reattachesToEcuAlreadyInDiagMode() {
        for (echo in listOf(true, false)) {
            val (sim, _) = connected(echo)
            val again = Ecu16M(sim)
            val msgs = ArrayList<String>()
            again.connect(1_000, { msgs += it })
            assertEquals(echo, again.echo)
            assertFalse(msgs.any { it.contains("handshake", ignoreCase = true) }, "should not need a handshake")
            assertEquals(234, again.readVar(Var.BARO))
        }
    }

    @Test fun liveDataRunning() {
        val (_, ecu) = connected(echo = true, running = true)
        val d = ecu.readLive()
        assertTrue(d.rpm in 1000..1200, "rpm ${d.rpm}")
        assertTrue(d.engineTurning)
        assertTrue(d.injectorMs in 2.0..2.6)
        assertTrue(d.batteryV in 13.5..14.2)
        assertEquals(8, d.tpsRaw)
    }

    @Test fun faultsDecodeAndClear() {
        val (sim, ecu) = connected(echo = true)
        sim.curSensorErr = 0x01
        var r = ecu.readFaults()
        assertEquals(listOf("Throttle position sensor"), r.current.map { it.name })
        assertEquals("Air temperature sensor", r.stored.single().name)
        assertTrue(r.stored.single().detail.contains("open circuit"))
        assertEquals(TestOutcome.PASSED, ecu.runTest(ActuatorTest.CLEAR_ERRORS, {}, { false }))
        assertTrue(ecu.stillConnected())
        r = ecu.readFaults()
        assertTrue(r.stored.isEmpty())
    }

    @Test fun testsRunWithAndWithoutEcho() {
        for (echo in listOf(true, false)) {
            val (_, ecu) = connected(echo)
            assertEquals(TestOutcome.PASSED, ecu.runTest(ActuatorTest.TACH, {}, { false }))
            assertTrue(ecu.stillConnected())
            assertEquals(234, ecu.readVar(Var.BARO))
        }
    }

    @Test fun testCanBeCancelled() {
        for (echo in listOf(true, false)) {
            val (_, ecu) = connected(echo, scale = 1.0)
            val t0 = System.nanoTime()
            val out = ecu.runTest(ActuatorTest.FUEL_PUMP, {}, { System.nanoTime() - t0 > 400_000_000 })
            assertEquals(TestOutcome.CANCELLED, out)
            assertTrue((System.nanoTime() - t0) / 1e9 < 5.0)
            assertTrue(ecu.stillConnected())
        }
    }

    @Test fun testRefusedWhileEngineRuns() {
        val (_, ecu) = connected(echo = true, running = true)
        assertFailsWith<EcuException> { ecu.runTest(ActuatorTest.COIL_1, {}, { false }) }
        assertTrue(ecu.readLive().rpm > 0, "session survives a refused test")
    }

    @Test fun partNumber() {
        val (_, ecu) = connected(echo = true)
        assertEquals("16M.B9 DEMO", ecu.readPartNumber())
    }

    @Test fun rejectsOutOfRangeRequests() {
        val (_, ecu) = connected(echo = true)
        assertFailsWith<IllegalArgumentException> { ecu.readVar(0x8F) }
        assertFailsWith<IllegalArgumentException> { ecu.readVar(0xAA) }
    }

    @Test fun mapGridPlacesSamplesInCells() {
        assertEquals(0, MapGrid.rpmCell(0))
        assertEquals(0, MapGrid.rpmCell(1200))
        assertEquals(1, MapGrid.rpmCell(1300))
        assertEquals(15, MapGrid.rpmCell(13000))
        assertEquals(8, MapGrid.rpmCell(5100))
        assertEquals(0.0, MapGrid.throttleDeg(8), 1e-9)
        assertEquals(0, MapGrid.tpsCell(8))
        assertEquals(15, MapGrid.tpsCell(255))
        assertEquals(1.1, MapGrid.tpsAxisDeg(0), 0.05)
        assertEquals(78.9, MapGrid.tpsAxisDeg(15), 0.05)
        for (p in MapTables.PRESETS) {
            assertTrue((1..15).all { p.rpmAxis[it] > p.rpmAxis[it - 1] && p.tpsAxisWords[it] > p.tpsAxisWords[it - 1] })
            assertFalse(p.hasFuel || p.hasIgnition)
        }
        assertEquals(10300, MapTables.PRESET_996.rpmAxis[15])
        assertEquals(10500, MapTables.PRESET_916.rpmAxis[15])
        assertEquals(11500, MapTables.PRESET_748.rpmAxis[15])
        // the lookup must never go backwards, or cells would be visited out of order
        val lookup = MapGrid.tables.tpsLookup
        for (i in 1..255) assertTrue(lookup[i] >= lookup[i - 1])
        assertEquals(30.0, MapGrid.throttleDeg(MapGrid.rawForDeg(30.0)), 0.8)
        assertEquals(null, MapGrid.tables.fuel(0, 0))
    }

    @Test fun cellUsageIgnoresDropouts() {
        val u = CellUsage()
        u.add(3, 2, 0.07)
        u.add(3, 2, 0.07)
        u.add(3, 2, 5.0)
        assertEquals(0.14f, u.snapshot()[2 * 16 + 3], 1e-5f)
        u.clear()
        assertEquals(0f, u.snapshot().sum())
    }

    @Test fun csvRowMatchesHeader() {
        val d = LiveData(5100, 2.304, 28.5, 747, 24, 85, 120, 13.94, 128, 0x06)
        val row = CsvLog.row(12.3456, d, PhoneData(speedKmh = 102.0, lat = 39.1, lon = -84.4, accuracyM = 4.0, accelX = 0.5, accelY = -1.25, accelZ = 0.0))
        assertEquals(CsvLog.HEADER.split(",").size, row.split(",").size)
        assertTrue(row.startsWith("12.346,5100,120,"))
        assertTrue(row.contains(",102.0,50.0,39.100000,-84.400000,4.0,0.50,-1.25,0.00"))
        val bare = CsvLog.row(0.0, d, PhoneData())
        assertEquals(CsvLog.HEADER.split(",").size, bare.split(",").size)
        assertTrue(bare.endsWith(",,,,,,,,"))
    }

    @Test fun pollerKeepsFastValuesFreshAndRotatesSlowOnes() {
        val (sim, ecu) = connected(echo = true, running = true)
        sim.riding = true
        val p = LivePoller(ecu)
        val first = p.next()
        assertTrue(first.rpm > 1000)
        assertEquals(0x02, first.fgstat and 0x02)
        val rpms = HashSet<Int>()
        val t0 = System.nanoTime()
        var n = 0
        while (System.nanoTime() - t0 < 1_500_000_000L) { rpms += p.next().rpm; n++ }
        assertTrue(n >= 12, "only $n samples in 1.5 s")
        assertTrue(rpms.size > 3)
        sim.engineRunning = false
        repeat(12) { p.next() }
        assertEquals(0, p.next().fgstat and 0x02)   // a slow value, picked up within one rotation
        p.reset()
        assertEquals(0, p.next().rpm)
    }

    @Test fun tornWordIsReadAgain() {
        // 34FFh rolling over to 3500h between the two halves must never come back as 3400h or 35FFh
        val seq = ArrayDeque(listOf(0x34, 0x00, 0x35, 0x00))
        val t = object : Transport {
            override val description = "scripted"
            private var pending: Byte? = null
            override fun setBaud(baud: Int) {}
            override fun write(bytes: ByteArray) { pending = seq.removeFirst().toByte() }
            override fun read(max: Int, timeoutMs: Int): ByteArray = pending?.let { pending = null; byteArrayOf(it) } ?: ByteArray(0)
            override fun purge() {}
            override fun close() {}
        }
        assertEquals(0x3500, Ecu16M(t).readWordStable(Var.REV_MSB, Var.REV_LSB))
    }

    @Test fun recordsASimulatedRide() {
        val (sim, ecu) = connected(echo = true, running = true)
        sim.riding = true
        val p = LivePoller(ecu)
        val usage = CellUsage()
        val out = java.io.File(System.getProperty("java.io.tmpdir"), "m16-ride-test.csv")
        val t0 = System.nanoTime()
        var last = 0L
        var rows = 0
        out.bufferedWriter().use { w ->
            w.write(CsvLog.HEADER); w.newLine()
            while (System.nanoTime() - t0 < 4_000_000_000L) {
                val d = p.next()
                val now = System.nanoTime()
                if (last != 0L) usage.add(MapGrid.rpmCell(d.rpm), MapGrid.tpsCell(d.tpsRaw), (now - last) / 1e9)
                last = now
                w.write(CsvLog.row((now - t0) / 1e9, d, PhoneData())); w.newLine()
                rows++
            }
        }
        val lines = out.readLines()
        assertEquals(rows + 1, lines.size)
        val times = lines.drop(1).map { it.substringBefore(',').toDouble() }
        assertTrue(times.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(rows >= 40, "only $rows rows in 4 s")
        assertEquals(4.0, usage.snapshot().sum().toDouble(), 0.3)
        assertTrue(usage.snapshot().count { it > 0f } >= 2)
    }

    /** A made-up image with the tables [shift] bytes away from the stock addresses. */
    private fun fakeImage(size: Int, shift: Int, withLookup: Boolean = true): ByteArray {
        val img = ByteArray(size) { 0xFF.toByte() }
        val base = 0x10000 - size
        fun put(addr: Int, v: Int) { img[addr - base] = v.toByte() }
        fun putWord(addr: Int, v: Int) { put(addr, v shr 8); put(addr + 1, v and 0xFF) }
        for (i in 0 until 16) {
            putWord(0xF0BE + shift + 2 * i, (9000 - 500 * i) * 4)          // 9000 rpm down to 1500
            putWord(0xF07E + shift + 2 * i, ((75 - 4.5 * i) * 409.6).toInt())
        }
        for (r in 0 until 16) for (c in 0 until 16) {
            put(0xF15E + shift + r * 16 + c, 200 - 10 * r - c)             // falls with RPM row and throttle column
            put(0xF49D + shift + r * 16 + c, 2 * (40 - r))
        }
        if (withLookup) for (i in 0 until 256) putWord(0xC100 + 2 * i, i * 130)
        for (i in 0 until 64) put(0x9000 + i, 0)                            // real firmware always has zero bytes
        return img
    }

    @Test fun chipImageIsReadWhateverItsLayout() {
        for ((size, shift) in listOf(0x10000 to 0, 0x10000 to 3, 0x8000 to -2)) {
            val t = ChipImage.parse(fakeImage(size, shift), "test.bin")!!
            assertEquals("test.bin", t.source)
            assertEquals(1500, t.rpmAxis[0])
            assertEquals(9000, t.rpmAxis[15])
            assertEquals(7.5, t.tpsAxisWords[0] / MapTables.WORDS_PER_DEGREE, 0.01)
            assertEquals(75.0, t.tpsAxisWords[15] / MapTables.WORDS_PER_DEGREE, 0.01)
            assertTrue(t.hasFuel && t.hasIgnition)
            assertEquals(200, t.fuel(15, 15))          // top RPM, wide open: first stored byte
            assertEquals(200 - 150 - 15, t.fuel(0, 0)) // lowest RPM, closed: last stored byte
            assertEquals(200 - 15, t.fuel(15, 0))
            assertEquals(40.0, t.ignitionDeg(15, 3)!!, 1e-9)
            assertEquals(25.0, t.ignitionDeg(0, 3)!!, 1e-9)
            assertEquals(130 * 200, t.tpsLookup[200])
        }
        // a table at the right address that does not behave like a map is left out
        val odd = fakeImage(0x10000, 0)
        for (i in 0 until 256) odd[0xF49D + i] = (if (i >= 224) 120 else 30).toByte()   // most advance at the lowest RPM
        val o = ChipImage.parse(odd, "odd.bin")!!
        assertTrue(o.hasFuel)
        assertFalse(o.hasIgnition)
        assertEquals(null, o.ignitionDeg(3, 3))
        // no lookup in the image: the sensor's usual characteristic stands in
        val t = ChipImage.parse(fakeImage(0x10000, 0, withLookup = false), "x.bin")!!
        assertEquals(MapTables.defaultLookup().toList(), t.tpsLookup.toList())
    }

    @Test fun damagedImagesAreNamedAsSuch() {
        assertEquals(null, ChipImage.problem(fakeImage(0x10000, 0).also { it[0x9000] = 0 }))
        assertTrue(ChipImage.problem(ByteArray(0x8000) { 0xFF.toByte() })!!.contains("blank"))
        assertTrue(ChipImage.problem(ByteArray(1000))!!.contains("1000 bytes"))
        // zeros turned into spaces, as happens when a binary is handled as text
        val mangled = fakeImage(0x10000, 0).also { it[0x9000] = 0 }.map { if (it == 0.toByte()) 0x20.toByte() else it }.toByteArray()
        assertTrue(ChipImage.problem(mangled)!!.contains("no zero bytes"))
        assertEquals(null, ChipImage.parse(mangled, "mangled.bin"))
    }

    @Test fun thingsThatAreNotChipImagesAreRefused() {
        assertEquals(null, ChipImage.parse(ByteArray(0x10000), "zeros.bin"))
        assertEquals(null, ChipImage.parse(ByteArray(0x10000) { (it % 7).toByte() }, "noise.bin"))
        assertEquals(null, ChipImage.parse(ByteArray(0x10000) { 0xFF.toByte() }, "blank.bin"))
        assertEquals(null, ChipImage.parse(ByteArray(1234) { it.toByte() }, "short.bin"))
        assertEquals(null, ChipImage.parse(fakeImage(0x10000, 40), "far.bin"))
    }

    @Test fun loadedTablesDriveTheGrid() {
        try {
            MapGrid.tables = ChipImage.parse(fakeImage(0x10000, 3), "test.bin")!!
            assertEquals(15, MapGrid.rpmCell(9000))
            assertEquals(0, MapGrid.rpmCell(1000))
            assertEquals(7, MapGrid.rpmCell(5000))
        } finally {
            MapGrid.tables = MapTables.DEFAULT
        }
        assertEquals(8, MapGrid.rpmCell(5000))
    }

    @Test fun trackIsParsedFromALog() {
        val sim = SimTrack()
        val d = LiveData(6000, 2.3, 28.0, 747, 24, 85, 120, 13.9, 128, 0x06)
        val lines = ArrayList<String>()
        lines += CsvLog.HEADER
        lines += CsvLog.row(0.0, d, PhoneData())                       // no fix yet
        var t = 0.1
        var p = sim.advance(6000, 0.5)
        repeat(5) { lines += CsvLog.row(t, d, p); t += 0.06 }           // same fix on several rows
        repeat(40) { p = sim.advance(6000, 0.5); lines += CsvLog.row(t, d, p); t += 0.5 }
        t += 30.0                                                       // tunnel
        repeat(10) { p = sim.advance(6000, 0.5); lines += CsvLog.row(t, d, p); t += 0.5 }
        val pts = Track.parse(lines.asSequence())
        assertEquals(51, pts.size)
        assertEquals(6000, pts[0].rpm)
        assertEquals(120.0, pts[0].kmh!!, 0.05)
        assertTrue(pts.all { kotlin.math.abs(it.lat - 43.9975) < 0.01 && kotlin.math.abs(it.lon - 11.3719) < 0.01 })
        val segs = Track.segments(pts)
        assertEquals(2, segs.size)
        assertEquals(41, segs[0].size)
        assertTrue(Track.parse(sequenceOf("nonsense")).isEmpty())
        assertTrue(Track.parse(emptySequence()).isEmpty())
    }

    @Test fun positionsAndInterpolationFollowTheBreakpoints() {
        assertEquals(0.0, MapGrid.rpmPos(500), 1e-9)
        assertEquals(0.5, MapGrid.rpmPos(1250), 1e-9)
        assertEquals(10.5, MapGrid.rpmPos(6500), 1e-9)       // 6000 to 7000 is one cell
        assertEquals(15.0, MapGrid.rpmPos(14000), 1e-9)
        assertEquals(0.0, MapGrid.tpsPos(0), 1e-9)
        assertEquals(15.0, MapGrid.tpsPos(255), 1e-9)
        val plane = { r: Int, t: Int -> 10.0 * r + t }
        assertEquals(10.0 * 3.25 + 7.5, MapGrid.bilinear(3.25, 7.5, plane), 1e-9)
        assertEquals(150.0 + 15, MapGrid.bilinear(15.0, 15.0, plane), 1e-9)
        assertEquals(0.0, MapGrid.bilinear(0.0, 0.0, plane), 1e-9)
        val t = ChipImage.parse(fakeImage(0x10000, 0), "t.bin")!!
        assertEquals(t.fuel(4, 9)!!.toDouble(), t.fuelAt(4.0, 9.0)!!, 1e-9)
        assertEquals((t.fuel(4, 9)!! + t.fuel(5, 9)!!) / 2.0, t.fuelAt(4.5, 9.0)!!, 1e-9)
        assertEquals(null, MapTables.DEFAULT.fuelAt(1.0, 1.0))
    }

    @Test fun cellMeansAverage() {
        val m = CellMeans()
        m.add(2, 1, 3.0)
        m.add(2, 1, 5.0)
        val s = m.snapshot()
        assertEquals(4.0f, s[16 + 2], 1e-6f)
        assertTrue(s[0].isNaN())
        m.clear()
        assertTrue(m.snapshot().all { it.isNaN() })
    }

    @Test fun sweepFindsSpikesButNotAHealthySweep() {
        val clean = TpsSweep()
        for (v in 8..230 step 3) clean.add(v)
        for (v in 230 downTo 8 step 3) clean.add(v)
        val c = clean.result()
        assertEquals(0, c.spikes)
        assertEquals(8, c.lowestRaw)
        assertEquals(230, c.highestRaw)
        assertTrue(c.reachedWideOpen && c.sweptEnough)

        val worn = TpsSweep()
        for (v in 8..230 step 3) worn.add(if (v == 101) 40 else if (v == 152) 250 else v)   // one dropout, one leap up
        val w = worn.result()
        assertEquals(2, w.spikes)

        val quick = TpsSweep()                         // brisk sweep: the turn at the top is not a spike
        for (v in 10..230 step 20) quick.add(v)
        for (v in 210 downTo 10 step 20) quick.add(v)
        assertEquals(0, quick.result().spikes)

        val snapped = TpsSweep()                       // throttle whacked open: a big step, not a spike
        repeat(20) { snapped.add(8) }
        repeat(20) { snapped.add(230) }
        assertEquals(0, snapped.result().spikes)
        assertEquals(222, snapped.result().biggestStep)
        assertEquals(0, TpsSweep().result().samples)
    }

    @Test fun logsAreComparedCellByCell() {
        fun log(injMs: Double, adv: Double, water: Int, extraCell: Boolean): Sequence<String> {
            val out = ArrayList<String>()
            out += CsvLog.HEADER
            repeat(10) { out += CsvLog.row(it * 0.07, LiveData(3000, injMs, adv, 747, 24, water, 60, 13.9, 128, 0x06), PhoneData()) }
            repeat(3) { out += CsvLog.row(1 + it * 0.07, LiveData(7000, injMs, adv, 747, 24, water, 180, 13.9, 128, 0x06), PhoneData()) }   // too few to count
            if (extraCell) repeat(10) { out += CsvLog.row(2 + it * 0.07, LiveData(9000, 6.0, 30.0, 747, 24, water, 220, 13.9, 128, 0x06), PhoneData()) }
            repeat(4) { out += CsvLog.row(3 + it * 0.07, LiveData(0, 0.0, 0.0, 747, 24, water, 8, 12.5, 128, 0x04), PhoneData()) }           // engine off
            return out.asSequence()
        }
        val a = LogCompare.cells(log(2.0, 20.0, 80, extraCell = false))!!
        val b = LogCompare.cells(log(2.2, 22.5, 60, extraCell = true))!!
        assertEquals(13, a.rows)
        assertEquals(80.0, a.meanWaterC!!, 1e-9)
        val cell = MapGrid.tpsCell(60) * 16 + MapGrid.rpmCell(3000)
        assertEquals(10, a.count[cell])
        assertEquals(2.0f, a.injMs[cell], 1e-3f)
        val d = LogCompare.diff(a, b)
        assertEquals(1, d.sharedCells)
        assertEquals(10.0f, d.injPct[cell], 0.01f)
        assertEquals(2.5f, d.advDeg[cell], 0.01f)
        assertEquals(10.0, d.meanInjPct, 0.01)
        assertEquals(255, d.injPct.count { it.isNaN() })
        assertEquals(null, LogCompare.cells(sequenceOf("a,b,c")))
        assertEquals(null, LogCompare.cells(emptySequence()))
    }

    @Test fun throttleTargetsSitOnTheRightSteps() {
        // 150 mV lies between reading 7 (137 mV) and reading 8 (157 mV)
        assertEquals(7..8, Throttle.stepsAround(150))
        assertEquals(Throttle.Fit.LOW, Throttle.fit(6, 150))
        assertEquals(Throttle.Fit.ON_TARGET, Throttle.fit(7, 150))
        assertEquals(Throttle.Fit.ON_TARGET, Throttle.fit(8, 150))
        assertEquals(Throttle.Fit.HIGH, Throttle.fit(9, 150))
        // 916 idle, 318 mV: readings 16 (314 mV) and 17 (333 mV)
        val t916 = Throttle.idleTargets.first { it.model == "916" }
        assertEquals(16..17, Throttle.stepsAround(t916.millivolts))
        assertEquals(314.0, Throttle.millivolts(16), 0.5)
        // every published target agrees with the firmware's own lookup to within one ECU step
        for (t in Throttle.idleTargets) {
            val steps = Throttle.stepsAround(t.millivolts)
            val lo = MapTables.DEFAULT.tpsLookup[steps.first] / MapTables.WORDS_PER_DEGREE
            val hi = MapTables.DEFAULT.tpsLookup[steps.last] / MapTables.WORDS_PER_DEGREE
            assertTrue(t.degrees > lo - 0.2 && t.degrees < hi + 0.2, "${t.model}: ${t.degrees} not between $lo and $hi")
        }
        assertEquals(Throttle.idleTargets.size, Throttle.idleTargets.map { it.model }.toSet().size)
    }

    /**
     * Connecting in the same instant the ignition comes on: the ECU's power-on bytes land in the
     * middle of the handshake. This once made a single-wire cable look like it had no echo, after
     * which every reading was the request byte coming back instead of the ECU's answer.
     */
    @Test fun echoIsJudgedCorrectlyWhenPowerOnBytesGetInTheWay() {
        for (echo in listOf(true, false)) {
            repeat(3) { attempt ->
                val sim = SimEcu(lineEcho = echo, testTimeScale = 0.05)
                sim.engineRunning = true
                sim.powerOn()
                Thread.sleep(attempt * 60L)              // 0, 60, 120 ms: before, during and just after the power-on bytes
                val ecu = Ecu16M(sim)
                ecu.connect(6_000, {})
                assertEquals(echo, ecu.echo, "echo=$echo attempt=$attempt")
                val d = ecu.readLive()
                assertTrue(d.rpm in 1000..1200, "rpm ${d.rpm} with echo=$echo attempt=$attempt")
                assertTrue(d.batteryV in 11.0..15.0, "battery ${d.batteryV}")
                assertTrue(d.waterTempC in 0..120, "water ${d.waterTempC}")
                assertTrue(ecu.readPartNumber().startsWith("16M"), ecu.readPartNumber())
            }
        }
    }

    /** A line with nothing driving it: every byte sent comes back as one byte of the given noise, and nothing else. */
    private class DeadLine(private val echoes: Boolean, private val noise: (Int) -> Int?) : Transport {
        override val description = "dead line"
        private val rx = java.util.concurrent.LinkedBlockingQueue<Byte>()
        private var n = 0
        override fun setBaud(baud: Int) {}
        override fun write(bytes: ByteArray) {
            for (b in bytes) {
                if (echoes) rx.add(b)
                noise(n++)?.let { rx.add(it.toByte()) }
            }
        }
        override fun read(max: Int, timeoutMs: Int): ByteArray {
            val out = ArrayList<Byte>()
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (out.size < max) {
                val left = deadline - System.nanoTime()
                val b = (if (left > 0) rx.poll(left, java.util.concurrent.TimeUnit.NANOSECONDS) else rx.poll()) ?: break
                out += b
            }
            return out.toByteArray()
        }
        override fun purge() = rx.clear()
        override fun close() {}
    }

    @Test fun lineNoiseIsNotMistakenForAnEcu() {
        // What an unpowered K-line adapter really returned on the bike: FFh, now and then with one bit missing.
        val pattern = intArrayOf(0xFF, 0xFF, 0xDF, 0xFF, 0xEF, 0xFF, 0xF7, 0xFF, 0xBF)
        val lines = ArrayList<String>()
        val ecu = Ecu16M(DeadLine(echoes = false) { pattern[it % pattern.size] }) { lines += it }
        val e = assertFailsWith<EcuException> { ecu.connect(1_500, {}) }
        assertTrue(e.message!!.contains("cannot hear its own bytes"), e.message)
        assertTrue(lines.any { it.contains("line noise") }, lines.joinToString("\n"))
        assertEquals(false, ecu.heardOwnBytes)
    }

    @Test fun aWorkingAdapterWithNoEcuSaysSo() {
        val ecu = Ecu16M(DeadLine(echoes = true) { null })
        val e = assertFailsWith<EcuException> { ecu.connect(1_500, {}) }
        assertTrue(e.message!!.contains("The adapter itself is working"), e.message)
        assertEquals(true, ecu.heardOwnBytes)
    }

    @Test fun aRealEcuWithDeadSensorsStillConnects() {
        // Unplugged temperature sensors read FFh. Two such values among six must not look like noise.
        val sim = SimEcu(lineEcho = true)
        sim.sensorsUnplugged = true
        sim.powerOn()
        Thread.sleep(500)
        val ecu = Ecu16M(sim)
        ecu.connect(3_000, {})
        assertEquals(200, ecu.readLive().waterTempC)
        assertTrue(ecu.readLive().batteryV > 8.0)
    }

    @Test fun positionCanBeLeftOutOfALog() {
        val d = LiveData(5100, 2.304, 28.5, 747, 24, 85, 120, 13.94, 128, 0x06)
        val row = CsvLog.row(1.0, d, PhoneData(speedKmh = 102.0, lat = 39.1, lon = -84.4, accuracyM = 4.0, accelX = 0.5, accelY = -1.25, accelZ = 0.0))
        val out = CsvLog.withoutPosition(sequenceOf(CsvLog.HEADER, row, "")).toList()
        assertEquals(CsvLog.HEADER, out[0])
        assertEquals(row.split(",").size, out[1].split(",").size)
        assertFalse(out[1].contains("39.1"))
        assertFalse(out[1].contains("-84.4"))
        assertTrue(out[1].contains(",102.0,50.0,,,4.0,0.50,-1.25,0.00"), out[1])
        assertEquals("", out[2])
        // a file from something else, with no such columns, passes through untouched
        assertEquals(listOf("a,b", "1,2"), CsvLog.withoutPosition(sequenceOf("a,b", "1,2")).toList())
    }

    @Test fun screenOffTallyTellsAStallFromAHealthyRecording() {
        val s = 1_000_000_000L
        val good = ScreenOffTally()
        good.row(0, PhoneData())
        good.screen(true, 1 * s)
        for (i in 1..600) good.row(1 * s + i * s / 10, PhoneData(lat = 39.0 + i / 10 * 1e-5, lon = -84.0, accelX = i * 0.01))
        good.screen(false, 61 * s)
        val g = good.verdict(70 * s)!!
        assertTrue(g.startsWith("Recording carried on") && g.contains("600 rows (10.0 a second)") && g.contains("every 1.0 s") && g.contains("accelerometer live"), g)

        val bad = ScreenOffTally()
        bad.screen(true, 0)
        for (i in 1..20) bad.row(i * s / 10, PhoneData())
        val b = bad.verdict(60 * s)!!
        assertTrue(b.startsWith("Recording stalled") && b.contains("no new GPS positions") && b.contains("accelerometer silent"), b)

        val brief = ScreenOffTally()
        brief.screen(true, 0); brief.screen(false, 2 * s)
        assertEquals(null, brief.verdict(10 * s))
    }

    @Test fun ecuBarometerIsJudgedAgainstThePhones() {
        assertTrue(BaroCheck.verdict(735, 737.4, true).startsWith("The ECU's barometer agrees"))
        val low = BaroCheck.verdict(680, 736.6, true)
        assertTrue(low.contains("reads 57 mmHg below") && low.contains("680 against 737"), low)
        assertTrue(BaroCheck.verdict(790, 737.0, true).contains("53 mmHg above"))
        assertTrue(BaroCheck.verdict(680, null, false).contains("no barometer"))
        assertTrue(BaroCheck.verdict(680, null, true).startsWith("Waiting"))
        assertEquals("phone 737, ECU 57 lower", BaroCheck.brief(680, 736.6))
        // the phone's pressure has its own column, empty when the phone has no sensor
        val d = LiveData(rpm = 0, injectorMs = 0.0, advanceDeg = 0.0, baroMmHg = 680, airTempC = 8, waterTempC = 20,
            tpsRaw = 16, batteryV = 12.5, tpsTrimRaw = 128, fgstat = 8)
        assertTrue(CsvLog.row(1.0, d, PhoneData(pressureMmHg = 736.62)).endsWith(",736.6,,,,,,,,,,,,"))
        assertTrue(CsvLog.row(1.0, d, PhoneData()).endsWith(",,,,,,,,,,,,,"))
        assertEquals(CsvLog.HEADER.split(",").size, CsvLog.row(1.0, d, PhoneData()).split(",").size)
        assertTrue(CsvLog.HEADER.contains(",phone_baro_mmhg"))
    }

    @Test fun mixtureScrewIsReadOnlyFromAPatchedChip() {
        val stock = SimEcu(lineEcho = true); stock.powerOn()
        val a = Ecu16M(stock) {}
        a.connect(5_000, {})
        assertEquals(false, a.detectScrewReadout())
        assertEquals(null, a.readScrew())

        val sim = SimEcu(lineEcho = true); sim.screwPatch = true; sim.screw = 0x60; sim.screwAtKeyOn = 0x60; sim.powerOn()
        val lines = mutableListOf<String>()
        val e = Ecu16M(sim) { lines += it }
        e.connect(5_000, {})
        assertTrue(e.detectScrewReadout())
        assertTrue(lines.any { it.startsWith("Mixture screw:") && it.contains("ignored by the ECU") }, lines.joinToString())
        val untouched = e.readScrew()!!
        assertEquals(false, untouched.inUse)
        assertEquals(0.0, untouched.trimMs(1100))
        assertTrue(untouched.describe().startsWith("Ignored by the ECU"), untouched.describe())
        sim.screw = 0x4F                               // turned 17 counts: the ECU takes it into use
        val used = e.readScrew()!!
        assertTrue(used.inUse)
        assertEquals(1831, used.kneeRpm)
        // the ECU's own arithmetic, checked against its code in an emulator: 4 us a count, rounded to even counts
        assertEquals(0.128, MixtureScrew(0x60, 0, true, 0x80, true, 0x20).trimMs(1100), 1e-9)
        assertEquals(0.512, MixtureScrew(0x00, 0, true, 0x80, true, 0x20).trimMs(), 1e-9)
        assertEquals(-0.504, MixtureScrew(0xFF, 0, true, 0x80, true, 0x20).trimMs(), 1e-9)
        assertEquals(0.0, MixtureScrew(0x80, 0, true, 0x80, true, 0x20).trimMs(), 1e-9)
        assertEquals(0.064, MixtureScrew(0x60, 0, true, 0x80, true, 0x20).trimMs(3662), 1e-3)   // twice the knee: half
        assertEquals(0.0, MixtureScrew(0x60, 0, true, 0x80, false, 0x20).trimMs(), 1e-9)       // chip has it switched off
        assertTrue(MixtureScrew(0x60, 0, true, 0x80, true, 0x20).describe().contains("adds 0.128 ms"))
        // the position has its own column in a log row, empty from a stock chip
        val d = LiveData(rpm = 0, injectorMs = 0.0, advanceDeg = 0.0, baroMmHg = 680, airTempC = 8, waterTempC = 20,
            tpsRaw = 16, batteryV = 12.5, tpsTrimRaw = 128, fgstat = 8)
        assertTrue(CsvLog.row(1.0, d.copy(screw = 0x4F, baroRaw = 227), PhoneData()).endsWith(",,79,227,,,,,,,,,,"))
        assertTrue(CsvLog.HEADER.endsWith(",phone_baro_mmhg,mix_screw,baro_raw,lambda_1,lambda_2,wb1_v,wb2_v,coil1_dwell_ms,coil2_dwell_ms,coil1_charge_ms,coil2_charge_ms,inj_vert_ms,gear"))
        assertEquals(CsvLog.HEADER.split(",").size, CsvLog.row(1.0, d, PhoneData()).split(",").size)
    }

    @Test fun aNewerReleaseIsToldFromAnOlderOne() {
        assertTrue(Updates.isNewer("v0.9.1", "0.9.0"))
        assertTrue(Updates.isNewer("0.10.0", "0.9.9"))      // numbers, not text: 10 is after 9
        assertTrue(Updates.isNewer("1.0", "0.9.9"))
        assertTrue(Updates.isNewer("0.9.0.1", "0.9.0"))
        assertFalse(Updates.isNewer("v0.9.0", "0.9.0"))
        assertFalse(Updates.isNewer("0.9", "0.9.0"))
        assertFalse(Updates.isNewer("0.8.7", "0.9.0"))
        assertFalse(Updates.isNewer("nightly", "0.9.0"))
        assertFalse(Updates.isNewer("", "0.9.0"))

        val answer = """{"url":"https://api.github.com/repos/x/y/releases/1","tag_name": "v0.9.1","name":"0.9.1","draft":false}"""
        assertEquals("0.9.1", Updates.newerIn(answer, "0.9.0"))
        assertNull(Updates.newerIn(answer, "0.9.1"))
        assertNull(Updates.newerIn(answer, "0.10.0"))
        assertNull(Updates.newerIn("""{"message":"Not Found"}""", "0.9.0"))
        assertNull(Updates.newerIn("<html>captive portal</html>", "0.9.0"))
        assertNull(Updates.newerIn("""{"tag_name":"v9.9.9\" onclick"}""", "0.9.0"))
    }

    @Test fun coilsAreReadOnlyFromAChipWithTheExtension() {
        // stock: the mark is absent, and nothing above 30h is ever asked for (a stock chip would not answer)
        val stock = SimEcu(lineEcho = true); stock.powerOn()
        val asked = mutableListOf<String>()
        val a = Ecu16M(stock) { asked += it }
        a.connect(5_000, {})
        assertEquals(false, a.detectExtensions())
        assertEquals(null, a.readCoils())
        assertFailsWith<EcuException> { a.readVar(Var.COIL1_DWELL) }        // and indeed it does not
        // version 1, screw only: no coils, and still nothing above 30h
        val v1 = SimEcu(lineEcho = true); v1.screwPatch = true; v1.powerOn()
        val b = Ecu16M(v1) {}
        b.connect(5_000, {})
        assertTrue(b.detectExtensions())
        assertTrue(b.screwReadout)
        assertEquals(false, b.coilReadout)
        // version 2: both
        val sim = SimEcu(lineEcho = true); sim.screwPatch = true; sim.coilPatch = true; sim.powerOn()
        val lines = mutableListOf<String>()
        val e = Ecu16M(sim) { lines += it }
        e.connect(5_000, {})
        assertTrue(e.detectExtensions())
        assertTrue(e.screwReadout && e.coilReadout)
        assertTrue(lines.any { it.startsWith("Chip extension version 2: mixture screw, coil dwell") }, lines.joinToString())
        assertTrue(lines.any { it.startsWith("Coils: dwell 3.12 and 3.28 ms") }, lines.joinToString())
        val c = e.readCoils()!!
        assertEquals(listOf(3120, 3280), c.dwellUs)
        assertEquals(listOf(2420, 2660), c.chargeUs)
        assertEquals(3120, c.fixedDwellUs)                                    // 39 x 40 x 2 us: what A0h gives
        assertEquals(1.0, c.share(0)); assertEquals(1.05, c.share(1))
        assertTrue(c.describe(1).contains("105%"), c.describe(1))
        sim.coilMultiplier = intArrayOf(0xFF, 0x80)
        val d = e.readCoils()!!
        assertTrue(d.atCeiling(0) && d.describe(0).contains("longest"))
        assertTrue(d.atFloor(1) && d.describe(1).contains("shortest"))
        // a session samples them every couple of seconds, and they go into the log
        val s = CableSession(SimEcu(lineEcho = true).apply { coilPatch = true; powerOn() })
        s.connect(5_000, {})
        assertTrue(s.detectExtensions())
        assertEquals(false, s.screwReadout)                                   // extension without the screw
        val got = s.next().data
        assertEquals(3120, got.coils!!.dwellUs[0])
        assertTrue(CsvLog.row(1.0, got, PhoneData()).endsWith(",3.120,3.280,2.420,2.660,,"))
        s.close()
    }

    @Test fun theBikeChangesWhatThingsAreCalledAndNothingThatIsSent() {
        try {
            assertEquals(Bike.DUCATI_TWIN, Bike.current)
            assertEquals(Bike.DUCATI_TWIN, Bike.of(null)); assertEquals(Bike.DUCATI_TWIN, Bike.of("nonsense"))
            assertEquals(Bike.MV_750, Bike.of("mv750"))
            val raw = mapOf(Var.CUR_SENSOR_ERR to 0x02, Var.CUR_OUTPUT_ERR to 0x02)
            assertEquals(listOf("Barometric pressure sensor", "Ignition coil 1"), Faults.report(raw).current.map { it.name })
            assertEquals("Horizontal injector", ActuatorTest.INJECTOR_HORIZ.title)
            assertEquals(listOf("Horizontal coil", "Vertical coil"), listOf(ActuatorTest.COIL_1.title, ActuatorTest.COIL_2.title))
            val codes = ActuatorTest.entries.map { it.code }

            Bike.current = Bike.MV_750
            assertEquals(listOf("Air pressure sensor", "Ignition coil 1"), Faults.report(raw).current.map { it.name })
            assertEquals("Injectors, output 1", ActuatorTest.INJECTOR_HORIZ.title)
            assertEquals("Injectors, output 2", ActuatorTest.INJECTOR_VERT.title)
            assertTrue(ActuatorTest.COIL_1.what.contains("pair of cylinders"))
            assertEquals("Ignition coil 1", ActuatorTest.COIL_1.title)              // on a four nobody knows which pair
            assertEquals("Fuel pump", ActuatorTest.FUEL_PUMP.title)                 // where nothing differs, the same words
            assertEquals(codes, ActuatorTest.entries.map { it.code })
            assertTrue(ActuatorTest.entries.none { it.code == 0x8E || it.code == 0x8F })

            // the MV grids: sixteen rising breakpoints on each axis, to 13,800 rpm on the 750 and 12,500 on the 910
            assertEquals(listOf(13_800, 12_500), Bike.MV_750.presets.map { it.rpmAxis.last() })
            for (g in Bike.MV_750.presets) for (axis in listOf(g.rpmAxis, g.tpsAxisWords)) {
                assertEquals(16, axis.size); assertTrue(axis.toList().zipWithNext().all { (a, b) -> a < b })
            }
            assertEquals(3, Bike.DUCATI_TWIN.presets.size)

            // the ECU is spoken to exactly as before: a whole session, with the Ducati scaling
            val sim = SimEcu(lineEcho = true); sim.engineRunning = true; sim.powerOn()
            val s = CableSession(sim)
            s.connect(5_000, {})
            assertFalse(s.detectExtensions())
            assertTrue(s.next().data.rpm > 0)
        } finally {
            Bike.current = Bike.DUCATI_TWIN
        }
    }

    @Test fun a15MIsSentItsOwnTestCodes() {
        try {
            val sixteen = ActuatorTest.entries.associateWith { it.code }
            assertEquals(0x84, sixteen[ActuatorTest.CLEAR_ERRORS]); assertEquals(0x86, sixteen[ActuatorTest.TACH])

            Bike.current = Bike.DUCATI_15M
            assertEquals(
                mapOf(
                    ActuatorTest.FUEL_PUMP to 0x80, ActuatorTest.COIL_1 to 0x81, ActuatorTest.COIL_2 to 0x82,
                    ActuatorTest.CLEAR_ERRORS to 0x83, ActuatorTest.TACH to 0x85,
                    ActuatorTest.INJECTOR_HORIZ to 0x86, ActuatorTest.INJECTOR_VERT to 0x87,
                ),
                ActuatorTest.entries.associateWith { it.code },
            )
            assertTrue(ActuatorTest.entries.none { it.code == 0x84 || it.code == 0x8E || it.code == 0x8F })   // purge valve, and the resets
            assertEquals(ActuatorTest.entries.size, ActuatorTest.entries.map { it.code }.toSet().size)
            assertEquals("Horizontal injector", ActuatorTest.INJECTOR_HORIZ.title)                           // still a Ducati twin
            assertEquals("Horizontal coil", ActuatorTest.COIL_1.title)                                       // and 81h is its front coil

            // a 1.5M with a stored fault: clearing it has to go out as 83h, and does clear it
            val sim = SimEcu(lineEcho = true, testTimeScale = 0.01); sim.is15M = true
            sim.powerOn()
            Thread.sleep(500)
            val ecu = Ecu16M(sim)
            ecu.connect(3_000, {})
            assertEquals(1, ecu.readFaults().stored.size)
            // it names itself: ten characters, and the wrong setting is caught from them
            val pn = ecu.readPartNumber()
            assertEquals("6160051100", pn.take(Bike.DUCATI_15M.partNumberLength))
            assertNull(Bike.mismatch(pn, Bike.DUCATI_15M))
            assertTrue(Bike.mismatch(pn, Bike.DUCATI_TWIN)!!.contains("1.5M part number"))
            assertTrue(Bike.mismatch(pn, Bike.MV_750)!!.contains("Do not run tests"))
            assertTrue(Bike.mismatch("61600272013", Bike.DUCATI_15M)!!.contains("1.6M part number"))
            assertTrue(Bike.mismatch("6160043100.", Bike.DUCATI_15M)!!.contains("1.6M part number"))       // a stock 916
            assertNull(Bike.mismatch("...........", Bike.DUCATI_15M)); assertNull(Bike.mismatch("_UM999X ...", Bike.DUCATI_15M))   // blank or a tuner's
            assertNull(Bike.mismatch("61600272013", Bike.DUCATI_TWIN)); assertNull(Bike.mismatch("61600272013", Bike.MV_750))
            assertNull(Bike.mismatch("something else", Bike.DUCATI_TWIN)); assertNull(Bike.mismatch("", Bike.DUCATI_15M))
            assertEquals(8400, Bike.DUCATI_15M.presets.single().rpmAxis.last())
            assertEquals(TestOutcome.PASSED, ecu.runTest(ActuatorTest.CLEAR_ERRORS, {}, { false }))
            assertTrue(ecu.readFaults().stored.isEmpty())
            assertEquals(TestOutcome.PASSED, ecu.runTest(ActuatorTest.TACH, {}, { false }))
            assertEquals(TestOutcome.PASSED, ecu.runTest(ActuatorTest.INJECTOR_HORIZ, {}, { false }))
            assertEquals(listOf(0x83, 0x85, 0x86), sim.testsStarted.toList())

            // a whole session on it: the chip's name in the spare slots is not taken for an extension,
            // and nothing the app asks for is one of the requests a 1.5M does not answer
            val bike15 = SimEcu(lineEcho = true); bike15.is15M = true; bike15.engineRunning = true; bike15.powerOn()
            val lines = mutableListOf<String>()
            val s = CableSession(bike15) { lines += it }
            s.connect(5_000, {})
            assertFalse(s.detectExtensions())
            repeat(40) { assertTrue(s.next().data.rpm > 0) }
            assertTrue(s.readFaults().current.isEmpty())
            assertTrue(lines.none { it.contains("no reply", ignoreCase = true) || it.contains("timeout", ignoreCase = true) }, lines.joinToString("\n"))

            // the same ECU spoken to as a 1.6M would get 84h, which is not clear faults there
            Bike.current = Bike.DUCATI_TWIN
            assertEquals(sixteen, ActuatorTest.entries.associateWith { it.code })
        } finally {
            Bike.current = Bike.DUCATI_TWIN
        }
    }

    @Test fun theVerticalInjectorIsPolledOnlyFromAChipThatReportsIt() {
        // a stock chip: no request returns the vertical injector, so it stays blank
        val stock = SimEcu(lineEcho = true); stock.engineRunning = true; stock.powerOn()
        val a = CableSession(stock)
        a.connect(5_000, {})
        assertFalse(a.detectExtensions())
        repeat(20) { assertNull(a.next().data.injectorVertMs) }
        // version 4, with the stream turned off as on a cable that cannot carry it: polled
        val sim = SimEcu(lineEcho = true); sim.vertPatch = true; sim.engineRunning = true; sim.powerOn()
        val lines = mutableListOf<String>()
        val b = CableSession(sim) { lines += it }
        b.streamWanted = false
        b.connect(5_000, {})
        assertTrue(b.detectExtensions())
        assertTrue(lines.any { it.startsWith("Chip extension version 4:") && it.contains("vertical injector") }, lines.joinToString())
        val d = b.next().data
        assertFalse(b.streaming)
        assertEquals(d.injectorMs * 1.03, d.injectorVertMs!!, 0.05)
    }

    @Test fun streamsFromAChipThatCanAndFallsBackWhenItCannot() {
        // a frame survives a round trip, and junk and partial frames around it are skipped
        val vals = Stream.FIELDS.associate { (name, n) -> name to if (n == 2) 0x1234 else 0x42 }
        val buf = (listOf(0x52, 0xA5, 0x01) + Stream.frame(7, vals) + Stream.frame(8, vals).take(10)).toMutableList()
        val (seq, got) = Stream.take(buf)!!
        assertEquals(7, seq); assertEquals(vals, got)
        assertNull(Stream.take(buf))                                           // the second one is not whole yet
        val bad = Stream.frame(9, vals).toMutableList(); bad[10] = bad[10] xor 1
        assertNull(Stream.take(bad))                                           // a wrong sum is never taken

        // a chip that streams: samples come from frames, far faster than polling
        val sim = SimEcu(lineEcho = true); sim.streamPatch = true; sim.screwPatch = true; sim.engineRunning = true; sim.powerOn()
        val lines = mutableListOf<String>()
        val s = CableSession(sim) { lines += it }
        s.connect(5_000, {})
        assertTrue(s.detectExtensions())
        assertTrue(lines.any { it.startsWith("Chip extension version 3: mixture screw, coil dwell, stream") }, lines.joinToString())
        val first = s.next()
        assertTrue(s.streaming, lines.joinToString())
        assertTrue(lines.any { it.startsWith("Streaming at 250,000 baud") })
        val t0 = System.nanoTime()
        var n = 0
        while (System.nanoTime() - t0 < 1_000_000_000L) { s.next(); n++ }
        assertTrue(n in 50..70, "$n samples in a second")
        val d = s.next().data
        assertTrue(d.rpm > 0)
        assertEquals(3120, d.coils!!.dwellUs[0])
        assertEquals(d.injectorMs * 1.03, d.injectorVertMs!!, 0.01)
        assertNotNull(s.screw); assertNotNull(s.coils)
        assertTrue(first.data.injectorVertMs != null)
        // keep-alives keep it going for longer than the ECU's two-second patience
        val t1 = System.nanoTime()
        while (System.nanoTime() - t1 < 3_000_000_000L) s.next()
        assertTrue(sim.streaming)
        // reading faults stops the stream, answers normally, and the next sample starts it again
        val f = s.readFaults()
        assertFalse(s.streaming); assertFalse(sim.streaming)
        assertTrue(f.stored.isNotEmpty())
        s.next()
        assertTrue(s.streaming)
        // the tests still work: the stream is stopped first
        sim.engineRunning = false
        assertEquals(TestOutcome.PASSED, s.runTest(ActuatorTest.TACH, {}, { false }))
        s.close()
        assertFalse(sim.streaming)

        // a cable that cannot hold 250,000 baud: the app goes back to polling, and says why
        val slow = SimEcu(lineEcho = true); slow.streamPatch = true; slow.cableMaxBaud = 115_200; slow.powerOn()
        val said = mutableListOf<String>()
        val p = CableSession(slow) { said += it }
        p.connect(5_000, {})
        assertTrue(p.detectExtensions())
        val polled = p.next()
        assertFalse(p.streaming)
        assertTrue(said.any { it.contains("no good frame arrived at 250,000 baud") }, said.joinToString())
        assertTrue(polled.data.injectorVertMs == null)
        repeat(3) { p.next() }                                                 // polling works, and it does not ask again
        assertEquals(1, said.count { it.contains("no good frame") })
        p.close()

        // a stock chip is never asked
        val stock = SimEcu(lineEcho = true); stock.powerOn()
        val q = CableSession(stock) {}
        q.connect(5_000, {})
        assertFalse(q.detectExtensions())
        repeat(3) { q.next() }
        assertFalse(q.streaming)
        q.close()
    }
}
