package nl.dijkitech.wiimote_dsu

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private lateinit var channel: MethodChannel
    private lateinit var bluetoothServer: BluetoothDsuServer
    private var pendingStartResult: MethodChannel.Result? = null

    private val statusListener: (Map<String, Any?>) -> Unit = { status ->
        runOnUiThread {
            if (::channel.isInitialized) channel.invokeMethod("status", status)
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL)
        bluetoothServer = BluetoothDsuServer(this, statusListener)
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "start" -> startBluetoothServer(result)
                "stop" -> {
                    bluetoothServer.stop()
                    result.success(null)
                }
                "isRunning" -> result.success(bluetoothServer.isRunning)
                "openBluetoothSettings" -> openBluetoothSettings(result)
                else -> result.notImplemented()
            }
        }
    }

    private fun startBluetoothServer(result: MethodChannel.Result) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartResult = result
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT),
                REQUEST_BLUETOOTH_CONNECT
            )
            return
        }
        startServer(result)
    }

    private fun startServer(result: MethodChannel.Result) {
        try {
            bluetoothServer.start()
            result.success(null)
        } catch (e: Exception) {
            result.error("bluetooth_error", e.message, null)
        }
    }

    private fun openBluetoothSettings(result: MethodChannel.Result) {
        try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            result.success(null)
        } catch (e: Exception) {
            result.error("bluetooth_settings_error", e.message, null)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_BLUETOOTH_CONNECT) return
        val result = pendingStartResult
        pendingStartResult = null
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            result?.let { startServer(it) }
        } else {
            result?.error(
                "permission_denied",
                "Bluetooth permission is required for the DSU server",
                null
            )
        }
    }

    override fun onDestroy() {
        if (::bluetoothServer.isInitialized) bluetoothServer.stop()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "wiimote_dsu/bluetooth"
        private const val REQUEST_BLUETOOTH_CONNECT = 4242
    }
}
