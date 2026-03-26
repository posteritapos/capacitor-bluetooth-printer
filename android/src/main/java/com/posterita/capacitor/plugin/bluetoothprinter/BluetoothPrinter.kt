package com.posterita.capacitor.plugin.bluetoothprinter

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.PermissionState
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback

/**
 * BluetoothPrinter — Capacitor plugin for Android Bluetooth ESC/POS thermal printers.
 *
 * Communication: RFCOMM BluetoothSocket using the standard SPP UUID.
 * Threading:     connect() and sendEscPos() dispatch I/O to a background thread
 *                to avoid blocking the main/bridge thread.
 * Permissions:   Handled per Android API level:
 *                  ≥ API 31 (Android 12): BLUETOOTH_SCAN + BLUETOOTH_CONNECT
 *                  < API 31             : BLUETOOTH + BLUETOOTH_ADMIN (install-time)
 *                                        + ACCESS_FINE_LOCATION (runtime, for discovery)
 */
@CapacitorPlugin(
    name = "BluetoothPrinter",
    permissions = [
        Permission(
            strings = ["android.permission.BLUETOOTH_SCAN"],
            alias = "bluetoothScan",
        ),
        Permission(
            strings = ["android.permission.BLUETOOTH_CONNECT"],
            alias = "bluetoothConnect",
        ),
        Permission(
            strings = [
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ],
            alias = "location",
        ),
    ],
)
class BluetoothPrinter : Plugin() {

    // ─── State ────────────────────────────────────────────────────────────────

    private val printerManager = BluetoothPrinterManager()
    private var bluetoothAdapter: BluetoothAdapter? = null

    /** Devices accumulated during an active discovery scan. */
    private val discoveredDevices = mutableListOf<BluetoothDevice>()

    /**
     * Holds the pending PluginCall for discoverPrinters().
     * Marked @Volatile so the BroadcastReceiver (main thread) and Capacitor
     * executor thread both see the latest value.
     */
    @Volatile
    private var discoveryCall: PluginCall? = null

    /**
     * Receiver that collects ACTION_FOUND events and resolves the call on
     * ACTION_DISCOVERY_FINISHED. Registered/unregistered per-scan cycle.
     */
    private val discoveryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(
                                BluetoothDevice.EXTRA_DEVICE,
                                BluetoothDevice::class.java,
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                    device?.let { discoveredDevices.add(it) }
                }

                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    safeUnregisterReceiver()
                    val call = discoveryCall ?: return
                    discoveryCall = null
                    call.resolve(buildDeviceListResult(discoveredDevices))
                }
            }
        }
    }

    // ─── Plugin lifecycle ─────────────────────────────────────────────────────

    override fun load() {
        val btManager =
            context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = btManager?.adapter
    }

    override fun handleOnDestroy() {
        safeUnregisterReceiver()
        // Pending discovery call (if any) must not be left dangling
        discoveryCall?.reject(
            "Plugin destroyed while discovery was in progress",
            "DISCOVERY_CANCELLED",
        )
        discoveryCall = null
        printerManager.disconnect()
        super.handleOnDestroy()
    }

    // ─── Permission overrides ─────────────────────────────────────────────────

    /**
     * On Android < 12 (API < 31) the BLUETOOTH_SCAN and BLUETOOTH_CONNECT
     * permissions do not exist. Android's checkSelfPermission() returns DENIED
     * for unknown permission strings, which would incorrectly report them as
     * denied. Override to return "granted" for those aliases on older devices
     * because the equivalent capability is covered by install-time BLUETOOTH /
     * BLUETOOTH_ADMIN permissions declared in AndroidManifest.xml.
     */
    @PluginMethod
    override fun checkPermissions(call: PluginCall) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            val result = JSObject()
            result.put("bluetoothScan", "granted")
            result.put("bluetoothConnect", "granted")
            result.put("location", getPermissionState("location").toString())
            call.resolve(result)
            return
        }
        super.checkPermissions(call)
    }

    /**
     * On Android < 12, only request location (needed for discovery).
     * The Android 12+ BLUETOOTH_SCAN / BLUETOOTH_CONNECT aliases are skipped
     * because the OS has no such runtime permissions on this API level.
     */
    @PluginMethod
    override fun requestPermissions(call: PluginCall) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            requestPermissionForAlias("location", call, "onLegacyRequestPermissionsResult")
            return
        }
        super.requestPermissions(call)
    }

    @PermissionCallback
    private fun onLegacyRequestPermissionsResult(call: PluginCall) {
        val result = JSObject()
        result.put("bluetoothScan", "granted")
        result.put("bluetoothConnect", "granted")
        result.put("location", getPermissionState("location").toString())
        call.resolve(result)
    }

    // ─── Plugin methods ───────────────────────────────────────────────────────

    /**
     * Starts a Bluetooth classic discovery scan and resolves after the scan
     * window completes (~12 s) with all found devices.
     *
     * Permissions required:
     *   Android ≥ 12 : BLUETOOTH_SCAN
     *   Android < 12 : ACCESS_FINE_LOCATION
     */
    @PluginMethod
    fun discoverPrinters(call: PluginCall) {
        if (!guardBluetoothReady(call)) return

        if (discoveryCall != null) {
            call.reject("A discovery scan is already in progress", "DISCOVERY_IN_PROGRESS")
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                requestPermissionForAlias("bluetoothScan", call, "onDiscoverPermissionsResult")
                return
            }
        } else {
            if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
                requestPermissionForAlias("location", call, "onDiscoverPermissionsResult")
                return
            }
        }

        startDiscovery(call)
    }

    @PermissionCallback
    private fun onDiscoverPermissionsResult(call: PluginCall) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (getPermissionState("bluetoothScan") != PermissionState.GRANTED) {
                call.reject(
                    "BLUETOOTH_SCAN permission is required for device discovery",
                    "PERMISSION_DENIED",
                )
                return
            }
        } else {
            if (getPermissionState("location") != PermissionState.GRANTED) {
                call.reject(
                    "Location permission is required for Bluetooth discovery on Android < 12",
                    "PERMISSION_DENIED",
                )
                return
            }
        }
        startDiscovery(call)
    }

    /**
     * Returns all currently bonded (paired) Bluetooth devices without scanning.
     *
     * Permissions required:
     *   Android ≥ 12 : BLUETOOTH_CONNECT
     *   Android < 12 : none (BLUETOOTH is an install-time permission)
     */
    @PluginMethod
    fun listPairedPrinters(call: PluginCall) {
        if (!guardBluetoothReady(call)) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                requestPermissionForAlias("bluetoothConnect", call, "onListPermissionsResult")
                return
            }
        }

        resolveBondedDevices(call)
    }

    @PermissionCallback
    private fun onListPermissionsResult(call: PluginCall) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (getPermissionState("bluetoothConnect") != PermissionState.GRANTED) {
                call.reject(
                    "BLUETOOTH_CONNECT permission is required to list paired devices",
                    "PERMISSION_DENIED",
                )
                return
            }
        }
        resolveBondedDevices(call)
    }

    /**
     * Connects to a Bluetooth printer via RFCOMM (SPP UUID).
     * Runs on a background thread; resolves/rejects the call when done.
     *
     * Permissions required:
     *   Android ≥ 12 : BLUETOOTH_CONNECT
     *   Android < 12 : BLUETOOTH (install-time)
     */
    @PluginMethod
    fun connect(call: PluginCall) {
        val address = call.getString("address")
        if (address.isNullOrBlank()) {
            call.reject("Missing required parameter: address", "INVALID_ARGUMENT")
            return
        }
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            call.reject(
                "Invalid Bluetooth MAC address: $address. Expected format AA:BB:CC:DD:EE:FF",
                "INVALID_ADDRESS",
            )
            return
        }

        if (!guardBluetoothReady(call)) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                // Persist the address so the callback can retrieve it after the permission flow
                call.data.put("address", address)
                requestPermissionForAlias("bluetoothConnect", call, "onConnectPermissionsResult")
                return
            }
        }

        performConnect(call, address)
    }

    @PermissionCallback
    private fun onConnectPermissionsResult(call: PluginCall) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (getPermissionState("bluetoothConnect") != PermissionState.GRANTED) {
                call.reject(
                    "BLUETOOTH_CONNECT permission is required to connect to a printer",
                    "PERMISSION_DENIED",
                )
                return
            }
        }
        val address = call.getString("address")
        if (address.isNullOrBlank()) {
            call.reject("Missing required parameter: address", "INVALID_ARGUMENT")
            return
        }
        performConnect(call, address)
    }

    /**
     * Closes the current RFCOMM connection. Safe to call when not connected.
     */
    @PluginMethod
    fun disconnect(call: PluginCall) {
        try {
            printerManager.disconnect()
            call.resolve()
        } catch (e: Exception) {
            call.reject(
                "Failed to disconnect: ${e.message}",
                "DISCONNECT_FAILED",
                e,
            )
        }
    }

    /**
     * Writes raw ESC/POS bytes to the printer's output stream.
     * Runs on a background thread.
     *
     * Accepts either:
     *   `data`  — Base64-encoded string (preferred, lossless over JSON bridge)
     *   `bytes` — Array of integers 0–255
     */
    @PluginMethod
    fun sendEscPos(call: PluginCall) {
        if (!printerManager.isConnected()) {
            call.reject("No active printer connection", "NOT_CONNECTED")
            return
        }

        val payload: ByteArray? = resolveEscPosPayload(call)
        if (payload == null) return // resolveEscPosPayload already rejected the call

        if (payload.isEmpty()) {
            call.reject("ESC/POS payload is empty", "INVALID_ARGUMENT")
            return
        }

        Thread {
            try {
                printerManager.write(payload)
                call.resolve()
            } catch (e: Exception) {
                call.reject(
                    "Failed to send ESC/POS data: ${e.message}",
                    "WRITE_FAILED",
                    e,
                )
            }
        }.also { it.name = "BluetoothPrinter-Write" }.start()
    }

    // ─── Private helpers ──────────────────────────────────────────────────────

    /**
     * Guards every public method: ensures the hardware adapter is available and
     * that Bluetooth is currently enabled. Returns false (and rejects the call)
     * if either condition is not met.
     */
    private fun guardBluetoothReady(call: PluginCall): Boolean {
        val adapter = bluetoothAdapter
        if (adapter == null) {
            call.reject(
                "Bluetooth hardware is not available on this device",
                "BLUETOOTH_UNAVAILABLE",
            )
            return false
        }
        if (!adapter.isEnabled) {
            call.reject(
                "Bluetooth is currently disabled. Please enable Bluetooth and try again.",
                "BLUETOOTH_DISABLED",
            )
            return false
        }
        return true
    }

    /**
     * Registers the discovery BroadcastReceiver, cancels any ongoing scan, and
     * starts a new discovery. The PluginCall is resolved/rejected from within
     * the receiver when ACTION_DISCOVERY_FINISHED fires.
     *
     * The call is marked keepAlive so Capacitor does not invalidate it during
     * the ~12 s scan window.
     */
    private fun startDiscovery(call: PluginCall) {
        discoveredDevices.clear()
        discoveryCall = call
        call.setKeepAlive(true)

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }

        context.registerReceiver(discoveryReceiver, filter)

        val adapter = bluetoothAdapter ?: run {
            discoveryCall = null
            call.reject("Bluetooth adapter unavailable", "BLUETOOTH_UNAVAILABLE")
            safeUnregisterReceiver()
            return
        }

        if (adapter.isDiscovering) {
            adapter.cancelDiscovery()
        }

        val started = adapter.startDiscovery()
        if (!started) {
            discoveryCall = null
            safeUnregisterReceiver()
            call.reject(
                "The OS rejected the discovery request. Ensure location/scan permissions are granted.",
                "DISCOVERY_FAILED",
            )
        }
    }

    /**
     * Collects bonded devices and resolves the call immediately.
     * On Android 12+ this requires BLUETOOTH_CONNECT; SecurityException is
     * caught defensively in deviceToJSObject().
     */
    private fun resolveBondedDevices(call: PluginCall) {
        val bondedDevices: Set<BluetoothDevice> = try {
            bluetoothAdapter?.bondedDevices ?: emptySet()
        } catch (e: SecurityException) {
            call.reject(
                "Permission denied while accessing bonded devices: ${e.message}",
                "PERMISSION_DENIED",
            )
            return
        }
        call.resolve(buildDeviceListResult(bondedDevices.toList()))
    }

    /**
     * Opens an RFCOMM socket and connects on a background thread. Cancels
     * discovery before attempting the connection as required by the Android API.
     */
    private fun performConnect(call: PluginCall, address: String) {
        bluetoothAdapter?.cancelDiscovery()

        val device: BluetoothDevice = try {
            bluetoothAdapter!!.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            call.reject("Invalid device address: $address", "INVALID_ADDRESS")
            return
        }

        Thread {
            try {
                printerManager.connect(device)
                call.resolve()
            } catch (e: Exception) {
                call.reject(
                    "Failed to connect to $address: ${e.message}",
                    "CONNECTION_FAILED",
                    e,
                )
            }
        }.also { it.name = "BluetoothPrinter-Connect" }.start()
    }

    /**
     * Resolves the ESC/POS byte payload from the PluginCall.
     * Accepts either `data` (Base64) or `bytes` (number array).
     * Returns null and rejects the call if neither is valid.
     */
    private fun resolveEscPosPayload(call: PluginCall): ByteArray? {
        // Prefer Base64 `data` field
        val base64Data = call.getString("data")
        if (!base64Data.isNullOrBlank()) {
            return try {
                android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                call.reject(
                    "The `data` field is not valid Base64: ${e.message}",
                    "INVALID_ARGUMENT",
                )
                null
            }
        }

        // Fall back to `bytes` integer array
        val bytesArray = call.getArray("bytes")
        if (bytesArray != null && bytesArray.length() > 0) {
            return try {
                ByteArray(bytesArray.length()) { i -> bytesArray.getInt(i).and(0xFF).toByte() }
            } catch (e: Exception) {
                call.reject(
                    "The `bytes` array contains invalid values: ${e.message}",
                    "INVALID_ARGUMENT",
                )
                null
            }
        }

        call.reject(
            "sendEscPos requires either a `data` (Base64 string) or `bytes` (number array) field",
            "INVALID_ARGUMENT",
        )
        return null
    }

    /**
     * Builds a JSObject `{ devices: [...] }` from a list of BluetoothDevices.
     * Device name access is wrapped in a SecurityException guard for Android 12+.
     */
    private fun buildDeviceListResult(devices: List<BluetoothDevice>): JSObject {
        val array = JSArray()
        for (device in devices) {
            array.put(deviceToJSObject(device))
        }
        return JSObject().apply { put("devices", array) }
    }

    /**
     * Serialises a BluetoothDevice to a plain JSObject.
     * `device.name` and `device.type` require BLUETOOTH_CONNECT on Android 12+;
     * SecurityException is caught and gracefully defaulted so the device is
     * still returned with its address.
     */
    private fun deviceToJSObject(device: BluetoothDevice): JSObject {
        return JSObject().apply {
            put("address", device.address)
            try {
                put("name", device.name ?: "")
                put("type", device.type)
                put("bondState", device.bondState)
            } catch (e: SecurityException) {
                put("name", "")
                put("type", 0)
                put("bondState", 10) // BOND_NONE
            }
        }
    }

    /**
     * Unregisters the discovery receiver safely; swallows the
     * IllegalArgumentException that Android throws when the receiver was never
     * registered (or was already unregistered).
     */
    private fun safeUnregisterReceiver() {
        try {
            context.unregisterReceiver(discoveryReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was not registered or already unregistered — safe to ignore
        }
    }
}
