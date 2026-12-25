package app.iaw16m.diag

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import m16.core.ActuatorTest
import m16.core.SimBox
import m16.core.SimEcu
import m16.core.SimTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Starts the app the way a phone does and walks through it against the simulated ECU. Nothing
 * here checks appearance; it exists to catch crashes before they reach a real device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSmokeTest {
    @get:Rule val compose = createComposeRule()

    private fun waitFor(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what")
            Thread.sleep(50)
        }
    }

    /** A session against the simulated ECU, engine running and wandering round the map, with made-up GPS. */
    private fun connectSimulated(vm: DiagViewModel) {
        val sim = SimEcu(lineEcho = true, testTimeScale = 0.3)
        sim.powerOn()
        sim.engineRunning = true
        sim.riding = true
        vm.connectForTest(sim, SimTrack()::advance)
        waitFor("connection") { vm.ui.value.conn == Conn.CONNECTED && vm.ui.value.live != null }
        // Connected is not enough: the numbers have to be the ECU's, not line noise taken at face value.
        val d = vm.ui.value.live!!
        assertTrue("rpm ${d.rpm}", d.rpm in 1000..11000)
        assertTrue("battery ${d.batteryV}", d.batteryV in 11.0..15.0)
        assertTrue("water ${d.waterTempC}", d.waterTempC in 0..120)
    }

    /** A starter dragging the battery down resets the ECU mid-session. The app should get the link back unaided. */
    @Test fun sessionSurvivesAnEcuReset() {
        val vm = DiagViewModel(ApplicationProvider.getApplicationContext<Application>())
        val sim = SimEcu(lineEcho = true, testTimeScale = 0.3)
        sim.powerOn()
        sim.engineRunning = true
        vm.connectForTest(sim, SimTrack()::advance)
        waitFor("connection") { vm.ui.value.conn == Conn.CONNECTED && vm.ui.value.live != null }

        sim.powerOff()
        waitFor("the loss to be noticed", 20_000) { vm.ui.value.conn == Conn.CONNECTING }
        assertTrue(vm.ui.value.status, vm.ui.value.status.startsWith("Reconnecting"))
        sim.powerOn()
        sim.engineRunning = true
        waitFor("reconnection", 30_000) { vm.ui.value.conn == Conn.CONNECTED }
        assertTrue(vm.logSnapshot().any { it.contains("Reconnected") })

        vm.disconnect()
        waitFor("disconnect") { vm.ui.value.conn == Conn.DISCONNECTED }
    }

    @Test fun viewModelStarts() {
        val vm = DiagViewModel(ApplicationProvider.getApplicationContext<Application>())
        assertEquals(Conn.DISCONNECTED, vm.ui.value.conn)
        assertEquals(0, vm.ui.value.preset)
    }

    @Test fun sessionRecordsALog() {
        val vm = DiagViewModel(ApplicationProvider.getApplicationContext<Application>())
        connectSimulated(vm)
        vm.startRecording()
        waitFor("rows in the log") { (vm.ui.value.rec?.rows ?: 0) > 20 }
        vm.stopRecording()
        val log = vm.ui.value.logs.first()
        assertTrue(log.file.readLines().size > 20)
        // a copy for sharing with the position left out: same rows and columns, the two position columns empty
        val original = log.file.readLines()
        val bare = vm.fileToShare(log, withPosition = false)
        assertTrue(bare.name.endsWith("_no_position.csv"))
        val lines = bare.readLines()
        assertEquals(original.size, lines.size)
        val head = lines[0].split(",")
        val lat = head.indexOf("gps_lat"); val lon = head.indexOf("gps_lon")
        assertTrue(lat > 0 && lon > 0)
        assertTrue(lines.drop(1).all { it.split(",").let { c -> c.size == head.size && c[lat].isEmpty() && c[lon].isEmpty() } })
        assertEquals(log.file, vm.fileToShare(log, withPosition = true))
        assertEquals("the recording itself is not altered", original, log.file.readLines())
        vm.openTrack(log)
        waitFor("track") { vm.ui.value.track != null }
        assertTrue(vm.ui.value.track!!.points.size >= 2)
        vm.setPreset(2)
        assertEquals(2, vm.ui.value.preset)
        vm.startSweep(); Thread.sleep(600); vm.stopSweep()
        assertNotNull(vm.ui.value.sweep)
        vm.disconnect()
        waitFor("disconnect") { vm.ui.value.conn == Conn.DISCONNECTED }
    }

    /**
     * The same app through a daughter box: the box's real firmware built for this machine, the
     * simulated ECU on its serial port, and a wideband on its first input. Skipped where there
     * is no C++ compiler to build the firmware with.
     */
    @Test fun sessionRunsThroughTheDaughterBox() {
        assumeTrue("box firmware not built: ${SimBox.whyNot}", SimBox.program() != null)
        val vm = DiagViewModel(ApplicationProvider.getApplicationContext<Application>())
        vm.setWidebandPreset(0, 0)                       // AEM X-Series on input 1
        assertEquals(listOf("AEM X-Series", null), vm.ui.value.wideband)
        val sim = SimEcu(lineEcho = true, testTimeScale = 0.05)
        sim.powerOn()
        sim.engineRunning = true
        sim.riding = true
        val box = SimBox(sim, analog = { 2500 to null })
        try {
            vm.connectBoxForTest(box, SimTrack()::advance)
            waitFor("connection through the box") { vm.ui.value.conn == Conn.CONNECTED && vm.ui.value.live != null }
            assertTrue(vm.ui.value.viaBox)
            val d = vm.ui.value.live!!
            assertTrue("rpm ${d.rpm}", d.rpm in 1000..11000)
            assertEquals(0.904, d.lambda1!!, 0.001)
            assertEquals(2.5, d.wb1Volts!!, 1e-9)
            assertEquals("16M.B9 DEMO", vm.ui.value.partNo)
            assertEquals(1, vm.ui.value.faults!!.stored.size)
            assertEquals("55 B0 80 80 80 85", vm.ui.value.wakeCode)
            waitFor("a sample rate") { vm.ui.value.pollHz > 10 }

            vm.startRecording()
            waitFor("rows in the log") { (vm.ui.value.rec?.rows ?: 0) > 40 }
            vm.stopRecording()
            val rows = vm.ui.value.logs.first().file.readLines()
            val head = rows[0].split(",")
            val body = rows.drop(1).map { it.split(",") }
            assertTrue(body.all { it.size == head.size })
            assertTrue(body.all { it[head.indexOf("lambda_1")] == "0.904" && it[head.indexOf("wb1_v")] == "2.500" && it[head.indexOf("lambda_2")] == "" })
            // row times come from the box's clock: evenly spaced, whatever the link did
            val t = body.map { it[0].toDouble() }
            assertTrue(t.zipWithNext { a, b -> b - a }.all { it > 0.005 && it < 0.5 })
            waitFor("lambda by cell") { vm.ui.value.lam1Means?.any { !it.isNaN() } == true }

            // changing the calibration mid-session reaches the box
            vm.setWidebandPreset(0, 1)
            waitFor("the new calibration") { vm.ui.value.live?.lambda1?.let { kotlin.math.abs(it - 1.0116) < 0.002 } == true }

            // the engine stops; a test runs through the box and the session carries on
            sim.riding = false; sim.engineRunning = false
            waitFor("engine stopped") { vm.ui.value.live?.engineTurning == false }
            vm.runTest(ActuatorTest.CLEAR_ERRORS)
            waitFor("the test", 30_000) { vm.ui.value.test?.finished == true }
            assertTrue(vm.ui.value.test!!.message, vm.ui.value.test!!.message.startsWith("Completed"))
            vm.dismissTest()
            waitFor("faults cleared") { vm.ui.value.faults?.stored?.isEmpty() == true }

            // the ECU loses power; the box finds it again and so does the app
            sim.powerOff()
            waitFor("the loss to be noticed", 20_000) { vm.ui.value.conn == Conn.CONNECTING }
            sim.powerOn()
            waitFor("reconnection", 30_000) { vm.ui.value.conn == Conn.CONNECTED }
            vm.disconnect()
            waitFor("disconnect") { vm.ui.value.conn == Conn.DISCONNECTED }
        } finally {
            box.stop()
            vm.setWidebandPreset(0, null)
        }
        assertEquals(null, box.lineFault())
    }

    @Test fun everyScreenDraws() {
        val vm = DiagViewModel(ApplicationProvider.getApplicationContext<Application>())
        compose.setContent { App(vm, onShareLog = {}, onRecord = { vm.startRecording() }, onShareFile = { _, _ -> }, onLoadChip = {}) }
        compose.onNodeWithText("Cable").assertExists()
        compose.onNodeWithText("Box").assertExists()
        compose.onNodeWithText("Demo").assertDoesNotExist()
        connectSimulated(vm)
        compose.waitForIdle()
        for (tab in listOf("Record", "Tests", "Log", "Live")) {
            compose.onAllNodesWithText(tab, substring = true)[0].performClick()
            compose.waitForIdle()
        }
        compose.onAllNodesWithText("Faults", substring = true)[0].performClick()
        compose.waitForIdle()
        // with no chip image loaded, the record screen says why the fuel and spark views are off
        compose.onAllNodesWithText("Record", substring = true)[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("no chip image is loaded", substring = true).assertExists()
        // full-screen tools
        compose.runOnUiThread { vm.showSurface(true) }
        compose.waitForIdle()
        compose.onNodeWithText("Reset view").assertExists()
        compose.runOnUiThread { vm.showSurface(false); vm.showThrottle(true) }
        compose.waitForIdle()
        compose.onNodeWithText("Throttle setup").assertExists()
        compose.runOnUiThread { vm.showThrottle(false) }
        compose.waitForIdle()
        vm.disconnect()
    }

    private fun recordOne(vm: DiagViewModel, rows: Int): LogFile {
        val before = vm.ui.value.logs.map { it.name }.toSet()
        Thread.sleep(1100)                                   // file names carry the second they were started
        vm.startRecording()
        waitFor("rows in the log") { (vm.ui.value.rec?.rows ?: 0) > rows }
        vm.stopRecording()
        return vm.ui.value.logs.first { it.name !in before }
    }

    @Test fun compareAndStreetMapScreensDraw() {
        val vm = DiagViewModel(ApplicationProvider.getApplicationContext<Application>())
        compose.setContent { App(vm, onShareLog = {}, onRecord = {}, onShareFile = { _, _ -> }, onLoadChip = {}) }
        connectSimulated(vm)
        val first = recordOne(vm, 60)
        val second = recordOne(vm, 60)
        vm.pickCompare(first)
        assertEquals(first.name, vm.ui.value.compareFirst)
        vm.pickCompare(second)
        waitFor("comparison or a reason there is none") { vm.ui.value.compare != null || vm.ui.value.notice != null }
        compose.waitForIdle()
        if (vm.ui.value.compare != null) {
            compose.onNodeWithText("Compare logs").assertExists()
            compose.runOnUiThread { vm.closeCompare() }
            compose.waitForIdle()
        }
        vm.openTrack(second)
        waitFor("track") { vm.ui.value.track != null }
        compose.waitForIdle()
        compose.onNodeWithText("Speed").assertExists()
        compose.onNodeWithText("RPM").performClick()
        compose.waitForIdle()
        compose.runOnUiThread { vm.closeTrack() }
        compose.waitForIdle()
        vm.disconnect()
    }

    /** Told of a later release, the app says so once, and stops saying so when asked to. */
    @Test fun aLaterReleaseIsMentionedUntilSkipped() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = DiagViewModel(app)
        assertEquals(null, vm.ui.value.update)
        vm.noteLatest("""{"tag_name":"v${BuildInfo.VERSION}"}""")
        assertEquals("the same version is not an update", null, vm.ui.value.update)
        vm.noteLatest("""{"tag_name":"v99.0.1"}""")
        assertEquals("99.0.1", vm.ui.value.update)
        // It survives a restart without asking the network again.
        app.getSharedPreferences("settings", 0).edit().putLong("updateChecked", System.currentTimeMillis()).commit()
        assertEquals("99.0.1", DiagViewModel(app).also { it.checkForUpdate(now = System.currentTimeMillis()) }.ui.value.update)
        vm.skipUpdate()
        assertEquals(null, vm.ui.value.update)
        assertEquals(null, DiagViewModel(app).also { it.noteLatest("""{"tag_name":"v99.0.1"}""") }.ui.value.update)
        assertEquals("99.0.2", DiagViewModel(app).also { it.noteLatest("""{"tag_name":"v99.0.2"}""") }.ui.value.update)
    }

    /** Readings are kept as they arrive, and tapping one on the Live tab opens it large. */
    @Test fun aReadingOpensAsAGraphAndCloses() {
        val vm = DiagViewModel(ApplicationProvider.getApplicationContext<Application>())
        compose.setContent { App(vm, onShareLog = {}, onRecord = {}, onShareFile = { _, _ -> }, onLoadChip = {}) }
        connectSimulated(vm)
        waitFor("a few seconds of history") { vm.history.size > 20 }
        val battery = vm.history.envelope(m16.core.Trace.BATTERY, 60.0, 60).extremes
        assertNotNull("battery readings were kept", battery)
        assertTrue("and are the ECU's: $battery", battery!!.first in 11.0..15.0)
        assertTrue("no lambda on a cable", !vm.history.has(m16.core.Trace.LAMBDA_1))
        compose.waitForIdle()
        compose.onNodeWithText("BATTERY").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Freeze").assertExists()
        compose.onNodeWithText("5 minutes").performClick()
        compose.onNodeWithText("Freeze").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Resume").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Freeze").assertDoesNotExist()
        // Hold freezes the tiles on a copy; readings keep arriving underneath.
        compose.onNodeWithText("Hold").performClick()
        compose.waitForIdle()
        val held = vm.history.size
        waitFor("readings still arriving while held") { vm.history.size > held }
        compose.onNodeWithText("Resume").performClick()
        vm.disconnect()
    }

    /** Picking the bike renames things, swaps the grid, is remembered, and a fresh install is still a Ducati. */
    @Test fun theBikeIsPickedByHandAndRemembered() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("settings", 0)
        prefs.edit().clear().commit()
        try {
            val vm = DiagViewModel(app)
            assertEquals(m16.core.Bike.DUCATI_TWIN, vm.ui.value.bike)
            assertEquals("916", m16.core.MapGrid.tables.label)
            compose.setContent { App(vm, onShareLog = {}, onRecord = {}, onShareFile = { _, _ -> }, onLoadChip = {}) }
            compose.onNodeWithText("Ducati 1.6M").assertExists()            // the connect screen says what it is set up for
            compose.onNodeWithText("MV Agusta").assertDoesNotExist()        // and offers nothing else there
            compose.onNodeWithText("Ducati 1.6M").performClick()            // tapping it opens Settings, like the gear
            compose.waitForIdle()
            compose.onNodeWithText("MV Agusta").performClick()
            compose.onNodeWithText("Close").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("MV Agusta").assertExists()
            compose.onNodeWithText("Ducati 1.6M").assertDoesNotExist()
            compose.waitForIdle()
            assertEquals(m16.core.Bike.MV_750, vm.ui.value.bike)
            assertEquals("F4 750", m16.core.MapGrid.tables.label)
            assertEquals("Injectors, output 1", m16.core.ActuatorTest.INJECTOR_HORIZ.title)

            vm.setPreset(1)
            assertEquals("Brutale 910", m16.core.MapGrid.tables.label)

            val again = DiagViewModel(app)                      // the next launch
            assertEquals(m16.core.Bike.MV_750, again.ui.value.bike)
            assertEquals("Brutale 910", m16.core.MapGrid.tables.label)
            again.setBike(m16.core.Bike.DUCATI_TWIN)
            assertEquals("916", m16.core.MapGrid.tables.label)
            assertEquals("Horizontal injector", m16.core.ActuatorTest.INJECTOR_HORIZ.title)
        } finally {
            m16.core.Bike.current = m16.core.Bike.DUCATI_TWIN
            m16.core.MapGrid.tables = m16.core.MapTables.DEFAULT
            prefs.edit().clear().commit()
        }
    }

    /** Gear comes from engine speed against GPS speed while recording; sprockets are a setting and what a ride shows is kept. */
    @Test fun theGearIsWorkedOutWhileRecordingAndKept() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("settings", 0)
        prefs.edit().clear().commit()
        try {
            val vm = DiagViewModel(app)
            assertEquals(15 to 36, vm.ui.value.sprockets)               // the 916's, until told otherwise
            assertNull(vm.ui.value.gearsLearned)
            compose.setContent { App(vm, onShareLog = {}, onRecord = {}, onShareFile = { _, _ -> }, onLoadChip = {}) }
            compose.onNodeWithContentDescription("Settings").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Front sprocket").assertExists()
            compose.onNodeWithText("Nothing learned yet.").assertExists()
            compose.onNodeWithText("Close").performClick()

            connectSimulated(vm)
            assertNull("no gear without a recording: the GPS is not running", vm.ui.value.gear)
            assertEquals("connecting must not lose the setting", 15 to 36, vm.ui.value.sprockets)
            vm.startRecording()
            // the made-up road does 50 rpm per km/h whatever the engine is doing: one gear, held
            waitFor("a gear", 30_000) { vm.ui.value.gear != null && (vm.ui.value.rec?.seconds ?: 0) >= 9 }
            val shown = vm.ui.value.gear!!
            vm.stopRecording()
            assertNull(vm.ui.value.gear)
            val lines = vm.ui.value.logs.first().file.readLines()
            assertEquals("gear", lines[0].split(",").last())
            assertTrue(lines.drop(1).count { it.split(",").last() == shown.toString() } > 20)
            val learned = vm.ui.value.gearsLearned
            assertNotNull(learned)
            assertEquals(6, learned!!.size)
            // not exactly 50: the made-up GPS has no delay, the app allows for a real one, and the engine speed is moving
            assertTrue("$learned", kotlin.math.abs(learned[shown - 1] / 50.0 - 1) < 0.05)
            vm.disconnect()
            waitFor("disconnect") { vm.ui.value.conn == Conn.DISCONNECTED }

            assertEquals(learned, DiagViewModel(app).ui.value.gearsLearned)      // the next launch starts from it
            vm.setSprockets(14, 36)                                              // a new sprocket: the old gearing is no guide
            assertEquals(14 to 36, vm.ui.value.sprockets)
            assertNull(vm.ui.value.gearsLearned)
            vm.setSprockets(3, 99)
            assertEquals(11 to 52, vm.ui.value.sprockets)

            vm.setPreset(1)                                                      // each model keeps its own
            assertEquals(14 to 38, vm.ui.value.sprockets)
            vm.setBike(m16.core.Bike.MV_750)                                     // no gearbox on file: nothing to set
            assertNull(vm.ui.value.sprockets)
        } finally {
            m16.core.Bike.current = m16.core.Bike.DUCATI_TWIN
            m16.core.MapGrid.tables = m16.core.MapTables.DEFAULT
            prefs.edit().clear().commit()
        }
    }

    /** The button answers in place, ignores an earlier Skip, and counts as the day's check. */
    @Test fun checkingForUpdatesByHand() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("settings", 0)
        prefs.edit().clear().commit()
        val vm = DiagViewModel(app)
        compose.setContent { App(vm, onShareLog = {}, onRecord = {}, onShareFile = { _, _ -> }, onLoadChip = {}) }
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithText("Check for updates").assertExists()

        vm.answerCheck(DiagViewModel.Fetched.Ok("""{"tag_name":"v${BuildInfo.VERSION}"}"""), now = 1_000L)
        assertEquals(UpdateCheck.UpToDate, vm.ui.value.updateCheck)
        assertEquals(1_000L, prefs.getLong("updateChecked", 0L))
        compose.waitForIdle()
        compose.onNodeWithText("Up to date").assertExists()

        vm.noteLatest("""{"tag_name":"v99.1.0"}""")
        vm.skipUpdate()
        assertEquals(null, vm.ui.value.update)
        vm.answerCheck(DiagViewModel.Fetched.Ok("""{"tag_name":"v99.1.0"}"""))
        assertEquals(UpdateCheck.Available("99.1.0"), vm.ui.value.updateCheck)
        compose.waitForIdle()
        compose.onNodeWithText("Get 99.1.0").assertExists()
        compose.onNodeWithText("Check for updates").assertDoesNotExist()

        vm.answerCheck(DiagViewModel.Fetched.Failed("couldn't reach GitHub"), now = 5_000L)
        assertEquals(UpdateCheck.Failed("couldn't reach GitHub"), vm.ui.value.updateCheck)
        assertTrue("a failure is not the day's check", prefs.getLong("updateChecked", 0L) != 5_000L)
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't reach GitHub").assertExists()
        compose.onNodeWithText("Check for updates").assertExists()
    }
}
