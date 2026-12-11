package m16.core

/** A raw serial link to the diagnostic line. Implemented by the USB adapter and by the simulator. */
interface Transport {
    val description: String
    fun setBaud(baud: Int)
    fun write(bytes: ByteArray)

    /** Returns as soon as [max] bytes are in hand, or with whatever arrived when [timeoutMs] runs out. */
    fun read(max: Int, timeoutMs: Int): ByteArray
    fun purge()
    fun close()
}

open class EcuException(message: String) : Exception(message)

/** The way to the ECU has gone (a radio link dropped), as distinct from the ECU going quiet. */
class LinkLostException(message: String) : EcuException(message)

fun ByteArray.hex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
fun Int.hex2(): String = "%02X".format(this and 0xFF)
