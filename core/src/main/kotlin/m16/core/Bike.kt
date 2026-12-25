package m16.core

/**
 * Which engine the 1.6M is bolted to. The ECU talks the same way on all of them: the same wake-up
 * bytes, the same request codes and the same test codes, and a part number that proves nothing
 * (the MV chips report one that a Ducati chip also carries, and tuned chips report blanks), so
 * nothing on the wire says for certain which bike it is and the choice is the rider's. What changes is what the answers
 * mean: which injector a time belongs to, what a test fires, what a sensor is called, and where
 * the map breakpoints sit.
 *
 * The MV entry comes from reading two chips, an F4 750 race chip and a Brutale 910 R chip, not
 * from a bike. In both the request table has the Ducati layout slot for slot, engine speed is
 * timed over the same half turn of the crank and reaches the map through the same arithmetic,
 * the throttle sensor table is the same table, and the eight tests have the same codes. The two
 * chips drive the same outputs. The 910 program can put two of them to other uses, one of which
 * is probably the engine brake valve (it takes the place of the 750's fault lamp), but both are
 * switched off in the chip read, and neither has a test or a fault bit, so there is nothing for
 * a tester to show. Not confirmed on a
 * bike: which cylinders each injector output and each coil serve, and the scale of the air
 * pressure reading.
 *
 * The 1.5M entry (Ducati 750 and 900 SS i.e., Monster 900 i.e.) is the one place where what is
 * sent differs: the reading requests are the 1.6M's, but six of the eight test codes are
 * different, see [testCode]. That table is from the author of ScanM16, who has run the 1.5M
 * codes on an ECU, and it agrees with the one 1.5M chip read here, a stock 2000 Monster 900 i.e.
 * (the later "A8" 1.5M): its request table has those test codes and no others apart from 8Dh,
 * each handler does what the 1.6M's test of that name does, engine speed goes through the same
 * arithmetic, and the throttle sensor table is the 1.6M's. Run in an emulator it sends the 1.6M's
 * wake-up bytes, takes the same handshake, and acknowledges each test. Unlike the 1.6M this ECU can be told
 * apart on the wire, since its part number is its own: see [mismatch]. The earlier "A0" 1.5M of
 * 1998 and 1999 has not been read.
 */
enum class Bike(
    val id: String,
    val label: String,
    val detail: String,
    /** What the injector time on the Live tab belongs to. */
    val injectorOf: String,
    /** Whether the throttle sensor setting figures in the app apply. They are Ducati's. */
    val throttleSetup: Boolean,
    val presets: List<MapTables>,
    /**
     * The gearbox that goes with each of [presets], where one is known. It seeds the gear
     * reading; without one the gears are learned from the ride alone.
     */
    val gearboxes: List<Gearbox?> = presets.map { null },
) {
    DUCATI_TWIN(
        "ducati", "Ducati 1.6M", "748, 916, 996, ST4 and the other Ducatis with the 1.6M",
        injectorOf = "horizontal cylinder", throttleSetup = true,
        presets = listOf(MapTables.PRESET_916, MapTables.PRESET_748, MapTables.PRESET_996),
        gearboxes = listOf(Gearbox.D916, Gearbox.D748, Gearbox.D996),
    ),
    MV_750(
        // the id is from when only the 750 chip had been read; it stays so a saved choice still loads
        "mv750", "MV Agusta", "the fours with the 1.6M: F4 750, Brutale 750 and 910, and the first F4 1000s. Read from two chips, not yet tried on a bike",
        injectorOf = "injector output 1", throttleSetup = false,
        presets = listOf(MapTables.PRESET_F4_750, MapTables.PRESET_BRUTALE_910),
    ),
    DUCATI_15M(
        "ducati15m", "Ducati 1.5M", "750 and 900 SS i.e. and Monster 900 i.e. Checked against one stock Monster chip, not yet tried on a bike",
        injectorOf = "horizontal cylinder", throttleSetup = false,
        presets = listOf(MapTables.PRESET_M900IE),
    );

    /** How many characters of part number the ECU holds. The 1.5M has ten, and its chip's name follows them. */
    val partNumberLength: Int get() = if (this == DUCATI_15M) 10 else 11

    /**
     * The code that starts a test on this ECU, or null where it is the 1.6M's. On the 1.5M the
     * coils, clear faults and tachometer each sit one lower and the horizontal injector moves to
     * 86h, so a 1.6M code sent to a 1.5M runs a different test. 84h, which clears faults on a
     * 1.6M, is the canister purge valve in the ScanM16 table; the Monster chip read has no 84h.
     */
    fun testCode(test: ActuatorTest): Int? = if (this != DUCATI_15M) null else when (test) {
        ActuatorTest.FUEL_PUMP -> 0x80
        ActuatorTest.COIL_1 -> 0x81
        ActuatorTest.COIL_2 -> 0x82
        ActuatorTest.CLEAR_ERRORS -> 0x83
        ActuatorTest.TACH -> 0x85
        ActuatorTest.INJECTOR_HORIZ -> 0x86
        ActuatorTest.INJECTOR_VERT -> 0x87
    }

    /** Title and description of a test on this bike, or null where the Ducati wording holds. */
    fun testText(test: ActuatorTest): Pair<String, String>? = if (this == DUCATI_15M) {
        // the 1.6M's tach test is described from its code; nothing is known of the 1.5M's beyond that it runs
        if (test == ActuatorTest.TACH) "Tachometer" to "Drives the tach output for a moment." else null
    } else if (this != MV_750) null else when (test) {
        ActuatorTest.INJECTOR_HORIZ -> "Injectors, output 1" to
            "Pulses the ECU's first injector output. On a four each output feeds more than one cylinder; which ones is not confirmed. " +
            "They will squirt whatever pressure is left in the rail."
        ActuatorTest.INJECTOR_VERT -> "Injectors, output 2" to
            "Pulses the ECU's second injector output. On a four each output feeds more than one cylinder; which ones is not confirmed. " +
            "They will squirt whatever pressure is left in the rail."
        ActuatorTest.COIL_1 -> "Ignition coil 1" to
            "Fires coil output 1 a few times. On a four each output fires a pair of cylinders. Keep hands and fuel vapour away from the plugs and leads."
        ActuatorTest.COIL_2 -> "Ignition coil 2" to
            "Fires coil output 2 a few times. On a four each output fires a pair of cylinders. Keep hands and fuel vapour away from the plugs and leads."
        else -> null
    }

    /** Name of a fault bit on this bike, or null where the Ducati name holds. */
    fun faultName(group: FaultGroup, bit: Int): String? = if (this != MV_750 || group != FaultGroup.SENSOR) null else when (bit) {
        1 -> "Air pressure sensor"
        2 -> "Lambda sensor (not fitted)"
        else -> null
    }

    companion object {
        /** The bike in use. Like [MapGrid.tables], one setting for the whole app. */
        @Volatile var current: Bike = DUCATI_TWIN

        /**
         * Part numbers seen in 1.6M chips: 61600272013 (both MV chips and one Ducati), 6160043100
         * (stock 916 and others); the rest are blank, zeros or a tuner's name. The one 1.5M chip
         * read reports 6160051100, which no 1.6M image seen carries.
         */
        private val PARTS_16M = listOf("616002720", "61600431")
        private const val PART_15M = "61600511"

        /**
         * What to tell the rider when the part number the ECU reports belongs to the other kind of
         * ECU than the one chosen, or null when it does not or cannot be told. It matters because
         * the two take different test codes. Only numbers actually seen are recognised, so an
         * unknown number says nothing.
         */
        fun mismatch(partNumber: String, chosen: Bike): String? = when {
            partNumber.startsWith(PART_15M) && chosen != DUCATI_15M ->
                "This ECU reports a 1.5M part number, but the app is set up for ${chosen.label}. " +
                    "Do not run tests: disconnect and choose Ducati 1.5M in Settings first, because the test codes differ."
            PARTS_16M.any { partNumber.startsWith(it) } && chosen == DUCATI_15M ->
                "This ECU reports a 1.6M part number, but the app is set up for Ducati 1.5M. " +
                    "Do not run tests: disconnect and choose the right ECU in Settings first, because the test codes differ."
            else -> null
        }

        fun of(id: String?): Bike = entries.firstOrNull { it.id == id } ?: DUCATI_TWIN
    }
}
