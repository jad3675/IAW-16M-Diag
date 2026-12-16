package m16.core

/**
 * Which engine the 1.6M is bolted to. The ECU talks the same way on all of them: the same wake-up
 * bytes, the same part number, the same request codes and the same test codes, so nothing on the
 * wire says which bike it is and the choice is the rider's. What changes is what the answers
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
) {
    DUCATI_TWIN(
        "ducati", "Ducati twin", "748, 916, 996, ST4 and the other Ducatis with the 1.6M",
        injectorOf = "horizontal cylinder", throttleSetup = true,
        presets = listOf(MapTables.PRESET_916, MapTables.PRESET_748, MapTables.PRESET_996),
    ),
    MV_750(
        // the id is from when only the 750 chip had been read; it stays so a saved choice still loads
        "mv750", "MV Agusta four", "F4 750, Brutale 750 and 910, and the F4 1000s that have the 1.6M. Read from two chips, not yet tried on a bike",
        injectorOf = "injector output 1", throttleSetup = false,
        presets = listOf(MapTables.PRESET_F4_750, MapTables.PRESET_BRUTALE_910),
    );

    /** Title and description of a test on this bike, or null where the Ducati wording holds. */
    fun testText(test: ActuatorTest): Pair<String, String>? = if (this != MV_750) null else when (test) {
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

        fun of(id: String?): Bike = entries.firstOrNull { it.id == id } ?: DUCATI_TWIN
    }
}
