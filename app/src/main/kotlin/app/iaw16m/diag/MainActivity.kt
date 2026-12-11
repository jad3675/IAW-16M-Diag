package app.iaw16m.diag

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider

class MainActivity : ComponentActivity() {
    private val vm: DiagViewModel by viewModels()
    private var askedForPermissions = false

    // Recording starts whatever the answer is. Without location there is simply no GPS speed in the log.
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.startRecording() }

    // The box is looked for whatever the answer is; without the permission the search says why it failed.
    private val bluetoothPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.connectBluetoothBox() }

    private val chipPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "chip image"
            vm.loadChip(uri, name)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        vm.checkForUpdate()
        setContent {
            App(vm, onShareLog = ::shareLog, onRecord = ::toggleRecording, onShareFile = ::shareFile,
                onLoadChip = { chipPicker.launch(arrayOf("*/*")) }, onConnectBox = ::connectBox)
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    /** Android 12 and later have Bluetooth permissions of their own; before that, scanning counts as location. */
    private fun connectBox() {
        val need = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = need.filterNot(::granted)
        if (missing.isEmpty()) vm.connectBluetoothBox() else bluetoothPermissions.launch(missing.toTypedArray())
    }

    private fun toggleRecording() {
        if (vm.ui.value.rec != null) {
            vm.stopRecording()
            return
        }
        val need = ArrayList<String>()
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            need += Manifest.permission.ACCESS_FINE_LOCATION
            need += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty() && !askedForPermissions) {
            askedForPermissions = true
            permissions.launch(need.toTypedArray())
        } else {
            vm.startRecording()
        }
    }

    private fun shareFile(f: LogFile, withPosition: Boolean) {
        val file = runCatching { vm.fileToShare(f, withPosition) }.getOrElse {
            vm.log("Could not prepare ${f.name} for sharing: ${it.message}")
            return
        }
        val uri = runCatching { FileProvider.getUriForFile(this, "app.iaw16m.diag.files", file) }.getOrElse {
            vm.log("Could not share ${file.name}: ${it.message}")
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share ${file.name}"))
    }

    private fun shareLog() {
        val text = vm.logSnapshot().joinToString("\n")
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "16M Diag log")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, "Share log"))
    }
}
