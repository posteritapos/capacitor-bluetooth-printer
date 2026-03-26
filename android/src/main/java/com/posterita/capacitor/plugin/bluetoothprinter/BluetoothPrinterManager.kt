package com.posterita.capacitor.plugin.bluetoothprinter

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/**
 * BluetoothPrinterManager
 *
 * Manages the lifecycle of a single RFCOMM BluetoothSocket connection to a
 * Classic Bluetooth thermal printer using the Serial Port Profile (SPP) UUID.
 *
 * Thread safety:
 *   - [connect] and [write] are expected to be called from a background thread.
 *   - [disconnect] and [isConnected] are synchronised and safe to call from any
 *     thread, including the main thread (e.g. when the plugin is destroyed).
 *
 * Reconnection:
 *   - Calling [connect] while a socket is already open will close the previous
 *     socket first, then open a new one.
 *   - After a failed write, the socket is automatically closed so the caller can
 *     detect the disconnection and attempt to reconnect if desired.
 */
class BluetoothPrinterManager {

    companion object {
        /**
         * Standard Bluetooth SPP (Serial Port Profile) UUID.
         * All Classic Bluetooth ESC/POS printers advertise this service.
         */
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    // ─── Connection state ─────────────────────────────────────────────────────

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var outputStream: OutputStream? = null

    // ─── Public API ───────────────────────────────────────────────────────────

    /**
     * Open an RFCOMM socket to [device] using the SPP UUID and connect.
     *
     * If a socket is already open it is closed first (gracefully — any
     * IOException during close is swallowed).
     *
     * A secure RFCOMM socket is tried first (`createRfcommSocketToServiceRecord`).
     * If the device rejects the SDP lookup we fall back to the insecure variant
     * which some budget thermal printers require.
     *
     * @throws IOException if the socket cannot be created or the connection fails.
     */
    @Throws(IOException::class)
    fun connect(device: BluetoothDevice) {
        // Close any stale connection before opening a new one
        disconnect()

        val newSocket = createSocket(device)

        try {
            newSocket.connect()
        } catch (primary: IOException) {
            runCatching { newSocket.close() }
            // Re-throw with a descriptive message
            throw IOException("connect() failed for ${device.address}: ${primary.message}", primary)
        }

        socket = newSocket
        outputStream = newSocket.outputStream
    }

    /**
     * Write [bytes] to the printer output stream and flush.
     *
     * If the write fails (e.g. printer powered off mid-job) the socket is closed
     * automatically so [isConnected] returns false and the caller knows to
     * reconnect before the next job.
     *
     * @throws IOException if the stream cannot be written to.
     */
    @Synchronized
    @Throws(IOException::class)
    fun write(bytes: ByteArray) {
        val stream = outputStream
            ?: throw IOException("write() called while not connected to any printer")
        try {
            stream.write(bytes)
            stream.flush()
        } catch (e: IOException) {
            // Connection lost mid-write; clean up so callers detect disconnection
            runCatching { disconnect() }
            throw IOException("write() failed: ${e.message}", e)
        }
    }

    /**
     * Close the output stream and RFCOMM socket, releasing all resources.
     * Safe to call multiple times or when already disconnected.
     */
    @Synchronized
    fun disconnect() {
        outputStream?.let {
            runCatching { it.close() }
            outputStream = null
        }
        socket?.let {
            runCatching { it.close() }
            socket = null
        }
    }

    /**
     * Returns true if the underlying BluetoothSocket reports an active connection.
     *
     * Note: `BluetoothSocket.isConnected` only reflects the last known state; it
     * may still return true briefly after the remote device has disconnected until
     * a write attempt fails.
     */
    fun isConnected(): Boolean = socket?.isConnected == true

    // ─── Private helpers ──────────────────────────────────────────────────────

    /**
     * Creates a BluetoothSocket for [device].
     *
     * Strategy:
     *   1. Try `createRfcommSocketToServiceRecord` (performs SDP lookup, secure).
     *   2. On IOException, fall back to `createInsecureRfcommSocketToServiceRecord`
     *      (skips SDP, connects directly on RFCOMM channel 1; required by some
     *      low-cost printers that do not properly advertise their SDP record).
     *
     * @throws IOException if both methods fail.
     */
    @Throws(IOException::class)
    private fun createSocket(device: BluetoothDevice): BluetoothSocket {
        return try {
            device.createRfcommSocketToServiceRecord(SPP_UUID)
        } catch (secure: IOException) {
            try {
                device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            } catch (insecure: IOException) {
                throw IOException(
                    "Cannot create RFCOMM socket for ${device.address}. " +
                        "Secure: ${secure.message}. Insecure: ${insecure.message}",
                    insecure,
                )
            }
        }
    }
}
