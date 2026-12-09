package app.iaw16m.diag

import android.hardware.usb.UsbDeviceConnection
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.util.SerialInputOutputManager
import m16.core.Transport
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** K-line cable on the phone's USB port. Reads are pumped into a queue so short timeouts never drop bytes. */
class UsbTransport(
    driver: UsbSerialDriver,
    connection: UsbDeviceConnection,
    private val onError: (String) -> Unit,
) : Transport {
    private val port: UsbSerialPort = driver.ports[0]
    private val rx = LinkedBlockingQueue<Byte>()
    private val io: SerialInputOutputManager
    val isFtdi = driver is FtdiSerialDriver

    private val adapter: String =
        "${driver.javaClass.simpleName.removeSuffix("SerialDriver")} " +
            "%04X:%04X".format(driver.device.vendorId, driver.device.productId) +
            (driver.device.productName?.let { " ($it)" } ?: "")
    private var latencyNote = ""

    override val description: String get() = adapter + latencyNote

    init {
        port.open(connection)
        port.setParameters(1200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        runCatching { port.dtr = true }
        runCatching { port.rts = true }
        // FTDI chips hold received bytes for 16 ms by default; that would cap the poll rate.
        // Measured on the bike: with the default every request took 16.4 ms and logging ran at 7 rows a second.
        (port as? FtdiSerialDriver.FtdiSerialPort)?.let { ftdi ->
            latencyNote = runCatching {
                ftdi.latencyTimer = 1
                ", latency timer ${ftdi.latencyTimer} ms"
            }.getOrElse { ", latency timer could not be set (${it.message}); expect about 7 rows a second" }
        }
        io = SerialInputOutputManager(port, object : SerialInputOutputManager.Listener {
            override fun onNewData(data: ByteArray) {
                for (b in data) rx.add(b)
            }

            override fun onRunError(e: Exception) {
                onError(e.message ?: e.javaClass.simpleName)
            }
        })
        io.start()
    }

    override fun setBaud(baud: Int) {
        port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
    }

    override fun write(bytes: ByteArray) {
        port.write(bytes, 500)
    }

    override fun read(max: Int, timeoutMs: Int): ByteArray {
        val out = ArrayList<Byte>(max)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (out.size < max) {
            val left = deadline - System.nanoTime()
            val b = if (left > 0) rx.poll(left, TimeUnit.NANOSECONDS) else rx.poll()
            if (b == null) break
            out += b
        }
        return out.toByteArray()
    }

    override fun purge() {
        runCatching { port.purgeHwBuffers(true, true) }
        rx.clear()
    }

    override fun close() {
        runCatching { io.stop() }
        runCatching { port.close() }
    }
}
