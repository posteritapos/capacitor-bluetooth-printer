/**
 * Represents a discovered or paired Bluetooth device.
 */
export interface BluetoothDevice {
  /** The human-readable display name of the device (may be null if unnamed). */
  name: string | null;
  /** The MAC address of the device in format "AA:BB:CC:DD:EE:FF". */
  address: string;
  /**
   * Bluetooth device type:
   *  0 = unknown, 1 = classic, 2 = BLE, 3 = dual
   */
  type: number;
  /**
   * Current bond (pairing) state:
   *  10 = none, 11 = bonding, 12 = bonded
   */
  bondState: number;
}

/**
 * Result returned by discoverPrinters().
 */
export interface DiscoverPrintersResult {
  /** All Bluetooth devices found during the discovery scan window (~12 seconds). */
  devices: BluetoothDevice[];
}

/**
 * Result returned by listPairedPrinters().
 */
export interface ListPairedPrintersResult {
  /** All currently bonded (paired) Bluetooth devices on this Android device. */
  devices: BluetoothDevice[];
}

/**
 * Options for connect().
 */
export interface ConnectOptions {
  /**
   * The MAC address of the target printer, e.g. "AA:BB:CC:DD:EE:FF".
   * Must be a valid 12-digit hex Bluetooth address.
   */
  address: string;
}

/**
 * Options for sendEscPos().
 *
 * Data format decision:
 * ─────────────────────
 * Base64 (`data`) is the primary format. Capacitor's JS bridge serialises all
 * values through JSON; raw `Uint8Array` / `ArrayBuffer` are not natively
 * supported and can silently lose bytes at object boundaries.
 * Base64 is a lossless, well-understood encoding and is safe across the bridge.
 *
 * The `bytes` property is provided as a convenience alternative when the caller
 * already has a numeric byte array; the native layer accepts either form.
 */
export interface SendEscPosOptions {
  /**
   * ESC/POS command buffer encoded as a Base64 string (preferred).
   *
   * Example:
   *   const encoder = new TextEncoder();
   *   const raw = encoder.encode('\x1b\x40Hello\n\x1d\x56\x41\x00');
   *   const data = btoa(String.fromCharCode(...raw));
   */
  data?: string;

  /**
   * Alternative: ESC/POS command buffer as an array of byte values (0–255).
   * Use when you have a Uint8Array or plain number array and want to avoid
   * encoding overhead.
   *
   * Example:
   *   const bytes = [0x1b, 0x40, 0x48, 0x65, 0x6c, 0x6c, 0x6f, 0x0a];
   */
  bytes?: number[];
}

/**
 * Permission state returned per-permission by checkPermissions()
 * and requestPermissions().
 */
export type BluetoothPermissionState = 'granted' | 'denied' | 'prompt';

/**
 * Reflects the current runtime permission status for each Bluetooth permission
 * group required by the plugin.
 *
 * Android 12+ (API 31+):
 *   bluetoothScan    → android.permission.BLUETOOTH_SCAN
 *   bluetoothConnect → android.permission.BLUETOOTH_CONNECT
 *
 * Android < 12:
 *   location         → ACCESS_FINE_LOCATION (required for BT discovery)
 *   bluetoothScan / bluetoothConnect are always 'granted' (install-time perms)
 */
export interface BluetoothPermissionsStatus {
  bluetoothScan: BluetoothPermissionState;
  bluetoothConnect: BluetoothPermissionState;
  location: BluetoothPermissionState;
}

/**
 * The BluetoothPrinter plugin interface.
 *
 * This plugin is Android-only. Calling any method on iOS or the web will
 * throw an `UnavailableException`.
 *
 * Typical flow:
 *   1. requestPermissions()      — ask for all needed runtime permissions
 *   2. discoverPrinters()        — scan for nearby devices  (or listPairedPrinters())
 *   3. connect({ address })      — open RFCOMM socket
 *   4. sendEscPos({ data })      — print
 *   5. disconnect()              — close socket
 */
export interface BluetoothPrinterPlugin {
  /**
   * Check the current status of all Bluetooth-related runtime permissions.
   *
   * @returns A `BluetoothPermissionsStatus` object containing the state of
   *   each permission alias.
   */
  checkPermissions(): Promise<BluetoothPermissionsStatus>;

  /**
   * Request all Bluetooth-related runtime permissions in a single prompt chain.
   *
   * On Android 12+ this includes BLUETOOTH_SCAN and BLUETOOTH_CONNECT.
   * On Android < 12 it includes ACCESS_FINE_LOCATION.
   *
   * @returns Updated `BluetoothPermissionsStatus` after the user responds.
   */
  requestPermissions(): Promise<BluetoothPermissionsStatus>;

  /**
   * Perform a Bluetooth classic discovery scan and return all found devices.
   *
   * The scan window is determined by the Android OS (typically ~12 seconds).
   * The returned Promise resolves once `ACTION_DISCOVERY_FINISHED` is broadcast.
   *
   * Requires:
   *   - Android 12+: BLUETOOTH_SCAN
   *   - Android < 12: ACCESS_FINE_LOCATION
   *
   * @returns List of discovered `BluetoothDevice` objects.
   * @throws `BLUETOOTH_UNAVAILABLE`  — device has no Bluetooth hardware
   * @throws `BLUETOOTH_DISABLED`     — Bluetooth adapter is off
   * @throws `PERMISSION_DENIED`      — required permission was not granted
   * @throws `DISCOVERY_IN_PROGRESS`  — a scan is already running
   * @throws `DISCOVERY_FAILED`       — the OS rejected startDiscovery()
   */
  discoverPrinters(): Promise<DiscoverPrintersResult>;

  /**
   * Return the list of already-paired (bonded) devices without scanning.
   *
   * This is instant and does not require location permission.
   *
   * Requires:
   *   - Android 12+: BLUETOOTH_CONNECT
   *
   * @returns List of bonded `BluetoothDevice` objects.
   * @throws `BLUETOOTH_UNAVAILABLE` — device has no Bluetooth hardware
   * @throws `BLUETOOTH_DISABLED`    — Bluetooth adapter is off
   * @throws `PERMISSION_DENIED`     — BLUETOOTH_CONNECT not granted (Android 12+)
   */
  listPairedPrinters(): Promise<ListPairedPrintersResult>;

  /**
   * Open an RFCOMM BluetoothSocket using the Serial Port Profile (SPP) UUID
   * and connect to the printer at the given MAC address.
   *
   * Discovery is cancelled before connecting (required by the Android API).
   * This operation runs on a background thread and is safe to call from JS.
   *
   * @param options.address MAC address of the target device.
   * @throws `BLUETOOTH_UNAVAILABLE`  — device has no Bluetooth hardware
   * @throws `BLUETOOTH_DISABLED`     — Bluetooth adapter is off
   * @throws `PERMISSION_DENIED`      — BLUETOOTH_CONNECT not granted (Android 12+)
   * @throws `INVALID_ARGUMENT`       — `address` field is missing
   * @throws `INVALID_ADDRESS`        — MAC address format is invalid
   * @throws `CONNECTION_FAILED`      — socket could not be opened or connected
   */
  connect(options: ConnectOptions): Promise<void>;

  /**
   * Close the current RFCOMM socket and release all associated resources.
   *
   * Safe to call even if not connected (will resolve successfully).
   *
   * @throws `DISCONNECT_FAILED` — error while closing the socket
   */
  disconnect(): Promise<void>;

  /**
   * Write raw ESC/POS command bytes to the connected printer's output stream.
   *
   * Provide either `data` (Base64 string) or `bytes` (number array), but not
   * both. If both are provided, `data` takes precedence.
   *
   * @param options.data  Base64-encoded ESC/POS bytes (preferred)
   * @param options.bytes Raw byte values 0–255 as a JavaScript number array
   * @throws `NOT_CONNECTED`     — no active connection
   * @throws `INVALID_ARGUMENT` — neither `data` nor `bytes` was supplied, or payload is empty
   * @throws `WRITE_FAILED`     — I/O error while writing to the socket output stream
   */
  sendEscPos(options: SendEscPosOptions): Promise<void>;
}
