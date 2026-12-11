package app.iaw16m.diag

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import m16.core.BoxChannel
import m16.core.BoxFrame
import m16.core.BoxLink
import m16.core.EcuException
import m16.core.LinkLostException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * The daughter box over Bluetooth LE: one characteristic that notifies, one that is written to,
 * a frame per packet. Nothing here knows what the frames mean; that is BoxSession's business.
 *
 * Never run against a real box. The link it speaks is tested end to end without the radio.
 */
@SuppressLint("MissingPermission")   // MainActivity asks for the Bluetooth permissions before any of this runs
class BleBoxChannel private constructor(
    private val device: BluetoothDevice,
    private val log: (String) -> Unit,
) : BoxChannel {
    private val rx = LinkedBlockingQueue<ByteArray>()
    private val ready = CountDownLatch(1)
    private val writeDone = Semaphore(1)
    @Volatile private var gone: String? = null
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var command: BluetoothGattCharacteristic? = null

    override val description: String = "Daughter box ${runCatching { device.name }.getOrNull() ?: device.address} over Bluetooth"

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // Short radio intervals: the box sends thirty samples a second.
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                gone = "The Bluetooth link to the box dropped (status $status)"
                ready.countDown()
                writeDone.release()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val service = g.getService(UUID.fromString(BoxLink.SERVICE_UUID))
            val stream = service?.getCharacteristic(UUID.fromString(BoxLink.STREAM_UUID))
            command = service?.getCharacteristic(UUID.fromString(BoxLink.COMMAND_UUID))
            val cccd = stream?.getDescriptor(CCCD)
            if (stream == null || command == null || cccd == null) {
                gone = "That device is not a 16M daughter box"
                ready.countDown()
                return
            }
            g.setCharacteristicNotification(stream, true)
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION") cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION") g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) gone = "Could not subscribe to the box (status $status)"
            ready.countDown()
        }

        // Android 13 and later
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { rx += value }

        @Deprecated("Before Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) @Suppress("DEPRECATION") c.value?.let { rx += it.copyOf() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) log("The box did not take a command (status $status)")
            writeDone.release()
        }
    }

    private fun open(context: Context, status: (String) -> Unit, cancelled: () -> Boolean) {
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!ready.await(200, TimeUnit.MILLISECONDS)) {
            if (cancelled()) throw EcuException("Cancelled")
            if (System.nanoTime() > deadline) throw EcuException("The box was found but did not answer")
        }
        gone?.let { throw EcuException(it) }
        // The box says how it is every two seconds, to anyone. A box whose owner has not chosen its
        // code yet has nothing to pair with, so say that instead of asking for a passkey.
        val heard = System.nanoTime() + 3_500_000_000L
        var said: BoxFrame.Status? = null
        while (said == null && System.nanoTime() < heard && !cancelled()) {
            said = rx.mapNotNull { BoxLink.parse(it) as? BoxFrame.Status }.lastOrNull()
            if (said == null) Thread.sleep(100)
        }
        if (said?.setUp == false) throw EcuException(BoxLink.HOW_TO_SET_UP)
        // Commands need a paired link. The first time, Android asks for the box's code.
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            status("Pair with the box: enter the six-digit code you chose for it")
            device.createBond()
            val until = System.nanoTime() + 90_000_000_000L
            var started = false
            while (device.bondState != BluetoothDevice.BOND_BONDED) {
                if (cancelled()) throw EcuException("Cancelled")
                gone?.let { throw EcuException(it) }
                if (device.bondState == BluetoothDevice.BOND_BONDING) started = true
                if (started && device.bondState == BluetoothDevice.BOND_NONE)
                    throw EcuException("Pairing with the box was not completed. The passkey is the six-digit code chosen on the box's setup page. " +
                        "If it is lost, hold the box's BOOT button for five seconds and set it up again.")
                if (System.nanoTime() > until) throw EcuException("Pairing with the box timed out")
                Thread.sleep(200)
            }
            log("Paired with the box")
        }
    }

    override fun receive(timeoutMs: Long): ByteArray? {
        rx.poll()?.let { return it }
        gone?.let { throw LinkLostException(it) }
        return rx.poll(timeoutMs, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    override fun send(command: ByteArray) {
        val g = gatt ?: return
        val c = this.command ?: return
        if (gone != null) return
        // one write at a time: Android drops a second one made before the first is acknowledged
        if (!writeDone.tryAcquire(3, TimeUnit.SECONDS)) log("The box was slow to take the last command")
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, command, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        } else {
            @Suppress("DEPRECATION") c.value = command
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION") g.writeCharacteristic(c)
        }
    }

    override fun close() {
        gone = gone ?: "Disconnected"
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val SCAN_MS = 7_000L

        /**
         * Finds a box and opens a link to it: the one at [preferred] if it is in range, otherwise
         * the strongest. Blocks; call it off the main thread. [remember] is given the address of
         * the box that was opened.
         */
        fun find(
            context: Context, preferred: String?, log: (String) -> Unit, remember: (String) -> Unit,
            status: (String) -> Unit, cancelled: () -> Boolean,
        ): BoxChannel {
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
                ?: throw EcuException("This phone has no Bluetooth")
            if (!adapter.isEnabled) throw EcuException("Bluetooth is switched off")
            val scanner = adapter.bluetoothLeScanner ?: throw EcuException("Bluetooth is switched off")
            val seen = ConcurrentHashMap<String, ScanResult>()
            val scan = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) { seen[result.device.address] = result }
            }
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(UUID.fromString(BoxLink.SERVICE_UUID))).build()
            scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan)
            try {
                val until = System.nanoTime() + SCAN_MS * 1_000_000
                // The box we used last time ends the search the moment it turns up.
                while (System.nanoTime() < until && !cancelled() && (preferred == null || !seen.containsKey(preferred))) Thread.sleep(100)
            } finally {
                runCatching { scanner.stopScan(scan) }
            }
            if (cancelled()) throw EcuException("Cancelled")
            val pick = preferred?.let { seen[it] } ?: seen.values.maxByOrNull { it.rssi }
                ?: throw EcuException("No daughter box found. It is powered with the ignition, and has to be within a few metres.")
            if (seen.size > 1) log("${seen.size} boxes in range; using ${pick.device.address}")
            status("Box found, connecting")
            val channel = BleBoxChannel(pick.device, log)
            try {
                channel.open(context, status, cancelled)
            } catch (e: Exception) {
                channel.close()
                throw e
            }
            remember(pick.device.address)
            return channel
        }
    }
}
