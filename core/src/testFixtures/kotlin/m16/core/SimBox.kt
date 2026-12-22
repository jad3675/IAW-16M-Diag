package m16.core

import java.io.DataInputStream
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A daughter box on a desk: the box firmware's protocol engine (firmware/lib/m16box in the IAW-16M-Box repo, C++)
 * built for this machine and run as a program, with [sim] on its serial port and this object as
 * the radio link. Both ends of the link and the ECU conversation run together, in real time.
 *
 * Needs a C++ compiler. [program] is null where there is none, and tests should skip then.
 */
class SimBox(
    val sim: SimEcu,
    warmBoot: Boolean = false,
    /** Millivolts at the two wideband inputs, null for a channel with nothing fresh. Null: no ADC fitted. */
    private val analog: (() -> Pair<Int?, Int?>)? = null,
    /** Also collect what the wifi page and the AiM logger would be sent. */
    tell: Boolean = false,
    /** A box straight out of the bag, whose owner has not chosen its code. */
    notSetUp: Boolean = false,
) : BoxChannel, AutoCloseable {
    override val description = "Simulated daughter box"

    val frames = CopyOnWriteArrayList<BoxFrame>()
    /** Baud and byte: everything the box sent the ECU. */
    val wire = CopyOnWriteArrayList<Pair<Int, Int>>()
    /** The line the wifi page gets for each sample, with [tell]. */
    val pageLines = CopyOnWriteArrayList<String>()
    /** One second of AiM packets for the latest sample, with [tell]. */
    @Volatile var aimSecond: List<ByteArray> = emptyList()
    /** Frames the box sent that [BoxLink] could not read. Should stay empty. */
    val unread = CopyOnWriteArrayList<String>()

    private val raw = LinkedBlockingQueue<ByteArray>()
    private val commands = ConcurrentLinkedQueue<ByteArray>()
    @Volatile private var quit = false
    @Volatile private var bridgeError: Throwable? = null
    private val proc: Process
    private val pump: Thread

    init {
        val exe = program() ?: error("box firmware not built: $whyNot")
        proc = ProcessBuilder(listOfNotNull(exe.path, if (warmBoot) "--boot=warm" else null, if (analog != null) "--analog" else null, if (tell) "--tell" else null, if (notSetUp) "--not-set-up" else null))
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        pump = thread(isDaemon = true, name = "box-bridge") {
            try { bridge() } catch (e: java.io.EOFException) { } catch (e: Throwable) { if (!quit) bridgeError = e }
        }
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
                    if (f.size > BoxLink.MAX_FRAME) unread += "frame of ${f.size} bytes"
                    BoxLink.parse(f)?.let { frames += it } ?: run { unread += f.hex() }
                    raw += f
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
                'A' -> {
                    val (a, b) = analog?.invoke() ?: (null to null)
                    val valid = (if (a != null) 1 else 0) or (if (b != null) 2 else 0)
                    val x = a ?: 0; val y = b ?: 0
                    out.write(byteArrayOf(valid.toByte(), x.toByte(), (x shr 8).toByte(), y.toByte(), (y shr 8).toByte())); out.flush()
                }
                'T' -> { val t = ByteArray(inp.readUnsignedByte()); inp.readFully(t); pageLines += String(t, Charsets.US_ASCII) }
                'M' -> {
                    val n = inp.readUnsignedByte()
                    aimSecond = List(n) { ByteArray(5).also { p -> inp.readFully(p) } }
                }
                else -> error("bridge out of step")
            }
        }
    }

    // ------------------------------------------------------------ BoxChannel

    override fun receive(timeoutMs: Long): ByteArray? {
        bridgeError?.let { throw LinkLostException("Link to the box lost: ${it.message}") }
        if (!proc.isAlive && raw.isEmpty()) throw LinkLostException("Link to the box lost")
        return raw.poll(timeoutMs, TimeUnit.MILLISECONDS)
    }

    override fun send(command: ByteArray) { commands += command }

    val commandsWaiting: Int get() = commands.size

    /** Null if every byte the box put on the line was one it may send; otherwise what was wrong. */
    fun lineFault(): String? {
        val bad = wire.firstOrNull { !mayBeSent(it.first, it.second) } ?: return null
        return "the box sent ${bad.second.hex2()}h at ${bad.first} baud"
    }

    /** Stops the firmware. Returns its exit code: 0, or 3 if its own guard had to stop a byte. */
    fun stop(): Int {
        quit = true
        if (!proc.waitFor(5, TimeUnit.SECONDS)) { proc.destroyForcibly(); proc.waitFor(2, TimeUnit.SECONDS) }
        pump.join(1000)
        return if (proc.isAlive) -1 else proc.exitValue()
    }

    override fun close() { stop() }

    companion object {
        private var built: File? = null
        /** Why [program] is null. */
        var whyNot: String? = null
            private set

        /**
         * The box's source, from its own repo: where M16_BOX says, or the repo this one is a submodule
         * of, or a clone beside this one. The tests run in a module's folder, one down from the root.
         */
        private fun firmware(): File? {
            System.getenv("M16_BOX")?.let { return File(it, "firmware") }     // told where: do not go looking elsewhere
            return listOf("../..", "../../IAW-16M-Box", "../../iaw-16m-box").map { File(it, "firmware") }
                .firstOrNull { File(it, "lib/m16box").isDirectory }
        }

        /**
         * The firmware built for this machine, building it first if need be. Null without its source or
         * a C++ compiler, and the tests are skipped; with M16_BOX set they are meant to run, so it throws.
         */
        fun program(): File? = find() ?: System.getenv("M16_BOX")?.let { error("box firmware not built: $whyNot") }

        @Synchronized
        private fun find(): File? {
            built?.let { return it }
            if (whyNot != null) return null
            val dir = firmware() ?: run { whyNot = "the IAW-16M-Box repo is not beside this one, and M16_BOX does not say where it is"; return null }
            val out = File("build/boxhost").apply { mkdirs() }
            val exe = File(out, if (System.getProperty("os.name").startsWith("Windows")) "m16box-host.exe" else "m16box-host")
            for (cxx in listOfNotNull(System.getenv("CXX"), "c++", "g++", "clang++")) {
                val ok = runCatching {
                    val p = ProcessBuilder(
                        cxx, "-std=c++17", "-O2", "-I", File(dir, "lib/m16box").path,
                        File(dir, "host/host_main.cpp").path, File(dir, "lib/m16box/m16_box.cpp").path, "-o", exe.path,
                    ).redirectErrorStream(true).start()
                    val said = p.inputStream.bufferedReader().readText()
                    if (p.waitFor() != 0) { whyNot = "$cxx failed:\n$said"; false } else true
                }.getOrDefault(false)
                if (ok) { built = exe.absoluteFile; whyNot = null; return built }
            }
            if (whyNot == null) whyNot = "no C++ compiler on the path"
            return null
        }

        private val ALLOWED_TESTS = ActuatorTest.entries.map { it.code }.toSet()

        /** Written independently of the firmware's own list: what a box may ever put on the line. */
        fun mayBeSent(baud: Int, b: Int): Boolean = when {
            b == 0x8E || b == 0x8F -> false
            baud == 1200 -> b == 0x0F || b == 0xAA || b == 0xCC
            else -> b in 1..Var.LAST_VALID || b == 0xAA || b == 0xFF || b in ALLOWED_TESTS
        }
    }
}
