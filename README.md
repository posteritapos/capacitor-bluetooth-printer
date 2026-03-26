# @posterita/capacitor-bluetooth-printer

Production-ready Capacitor plugin for Android Bluetooth ESC/POS thermal printers.

- **Platform**: Android only (iOS/Web throw `UnavailableException`)
- **Communication**: RFCOMM `BluetoothSocket` via the Serial Port Profile (SPP UUID `00001101-0000-1000-8000-00805F9B34FB`)
- **Android 12+ compatible**: Handles `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT` runtime permissions

---

## Plugin Architecture

```
capacitor-plugin/
├── src/
│   ├── definitions.ts       ← TypeScript interfaces & plugin contract
│   ├── index.ts             ← registerPlugin() + public exports
│   └── web.ts               ← Stub (throws UnavailableException on non-Android)
├── android/
│   ├── build.gradle
│   └── src/main/
│       ├── AndroidManifest.xml
│       └── java/com/posterita/capacitor/plugin/bluetoothprinter/
│           ├── BluetoothPrinter.kt         ← @CapacitorPlugin class
│           └── BluetoothPrinterManager.kt  ← RFCOMM connection lifecycle
├── package.json
├── tsconfig.json
└── rollup.config.mjs
```

---

## Install

```bash
npm install @posterita/capacitor-bluetooth-printer
npx cap sync android
```

---

## Android Setup

### 1. Add the plugin to `MainActivity.java` / `MainActivity.kt`

```kotlin
// android/app/src/main/java/.../MainActivity.kt
import com.getcapacitor.BridgeActivity

class MainActivity : BridgeActivity()
// No extra code needed — Capacitor auto-registers the plugin via the
// package name listed in capacitor.config.ts / capacitor.config.json.
```

### 2. Register the plugin (Capacitor 5+)

Capacitor auto-registers community/local plugins.  
For manual registration (if needed):

```kotlin
// In BridgeActivity.onCreate():
registerPlugin(BluetoothPrinter::class.java)
```

---

## API

### `checkPermissions()`

```typescript
const status = await BluetoothPrinter.checkPermissions();
// { bluetoothScan: 'granted', bluetoothConnect: 'granted', location: 'granted' }
```

### `requestPermissions()`

```typescript
const status = await BluetoothPrinter.requestPermissions();
```

### `discoverPrinters()`

Triggers a Bluetooth classic discovery scan (~12 seconds). Resolves when `ACTION_DISCOVERY_FINISHED` fires.

```typescript
const { devices } = await BluetoothPrinter.discoverPrinters();
devices.forEach(d => console.log(d.name, d.address));
```

### `listPairedPrinters()`

Returns already-bonded devices instantly (no scanning).

```typescript
const { devices } = await BluetoothPrinter.listPairedPrinters();
```

### `connect({ address })`

Opens an RFCOMM socket to the printer.

```typescript
await BluetoothPrinter.connect({ address: 'AA:BB:CC:DD:EE:FF' });
```

### `disconnect()`

```typescript
await BluetoothPrinter.disconnect();
```

### `sendEscPos({ data })`

Send raw ESC/POS bytes. Use **Base64-encoded strings** (preferred) or a **number array**.

```typescript
// Base64 approach (preferred)
await BluetoothPrinter.sendEscPos({ data: base64EncodedEscPosBytes });

// Byte array approach
await BluetoothPrinter.sendEscPos({ bytes: [0x1b, 0x40, 0x48, 0x65, 0x6c, 0x6c, 0x6f] });
```

---

## ESC/POS Data Handling

### Why Base64?

The Capacitor bridge serialises all call arguments through JSON.
`Uint8Array` / `ArrayBuffer` objects are **not natively supported** over the JSON bridge and can silently drop bytes or introduce encoding artefacts.

Base64 is:
- **Lossless**: every byte survives the round-trip
- **Universally supported**: standard `btoa()` / `Base64.decode()` on both ends
- **Slightly larger** (~33%) than raw bytes — acceptable for receipt-sized payloads

### Encoding ESC/POS commands to Base64

```typescript
import { BluetoothPrinter } from '@posterita/capacitor-bluetooth-printer';

function encodeEscPos(commands: number[]): string {
  const bytes = new Uint8Array(commands);
  let binary = '';
  bytes.forEach(b => (binary += String.fromCharCode(b)));
  return btoa(binary);
}

// ESC/POS: Initialize + print text + cut
const receipt = [
  // ESC @ — Initialize printer
  0x1b, 0x40,
  // "Hello, World!\n"
  0x48, 0x65, 0x6c, 0x6c, 0x6f, 0x2c, 0x20, 0x57, 0x6f, 0x72, 0x6c, 0x64, 0x21, 0x0a,
  // GS V A 0 — Full cut
  0x1d, 0x56, 0x41, 0x00,
];

await BluetoothPrinter.connect({ address: 'AA:BB:CC:DD:EE:FF' });
await BluetoothPrinter.sendEscPos({ data: encodeEscPos(receipt) });
await BluetoothPrinter.disconnect();
```

---

## Full Example (Angular / React / Vue)

```typescript
import { BluetoothPrinter, BluetoothDevice } from '@posterita/capacitor-bluetooth-printer';

export class PrintService {

  async printReceipt(printerAddress: string, lines: string[]): Promise<void> {
    // 1. Ensure permissions
    const status = await BluetoothPrinter.checkPermissions();
    if (status.bluetoothConnect !== 'granted' || status.bluetoothScan !== 'granted') {
      await BluetoothPrinter.requestPermissions();
    }

    // 2. Connect
    await BluetoothPrinter.connect({ address: printerAddress });

    // 3. Build ESC/POS payload
    const commands: number[] = [];
    commands.push(0x1b, 0x40);             // ESC @ — initialize

    for (const line of lines) {
      const encoded = new TextEncoder().encode(line + '\n');
      commands.push(...encoded);
    }

    commands.push(0x0a, 0x0a, 0x0a);      // 3× line feed
    commands.push(0x1d, 0x56, 0x41, 0x00); // GS V A 0 — full paper cut

    // 4. Encode to Base64 and send
    const bytes = new Uint8Array(commands);
    let binary = '';
    bytes.forEach(b => (binary += String.fromCharCode(b)));
    const data = btoa(binary);

    await BluetoothPrinter.sendEscPos({ data });

    // 5. Disconnect
    await BluetoothPrinter.disconnect();
  }

  async scanForPrinters(): Promise<BluetoothDevice[]> {
    await BluetoothPrinter.requestPermissions();
    const { devices } = await BluetoothPrinter.discoverPrinters();
    return devices;
  }

  async listPaired(): Promise<BluetoothDevice[]> {
    const { devices } = await BluetoothPrinter.listPairedPrinters();
    return devices;
  }
}
```

---

## Permissions Reference

| Permission | Platform | Type | Purpose |
|---|---|---|---|
| `BLUETOOTH` | Android < 12 | Install-time | Initiate Bluetooth connections |
| `BLUETOOTH_ADMIN` | Android < 12 | Install-time | Start/stop discovery |
| `BLUETOOTH_SCAN` | Android ≥ 12 | Runtime | Perform device discovery |
| `BLUETOOTH_CONNECT` | Android ≥ 12 | Runtime | Connect sockets, read device info, list bonded |
| `ACCESS_FINE_LOCATION` | Android < 12 | Runtime | Required by OS for BT discovery |
| `ACCESS_COARSE_LOCATION` | Android < 12 | Runtime | Complementary location permission |

The `neverForLocation` flag on `BLUETOOTH_SCAN` tells Android 12+ that scan results are not used to derive the user's location, which removes the requirement for location permission on Android 12+.

---

## Error Codes

| Code | Method(s) | Cause |
|---|---|---|
| `BLUETOOTH_UNAVAILABLE` | all | Device has no Bluetooth hardware |
| `BLUETOOTH_DISABLED` | all | Bluetooth adapter is turned off |
| `PERMISSION_DENIED` | discoverPrinters, listPairedPrinters, connect | User denied required permission |
| `DISCOVERY_IN_PROGRESS` | discoverPrinters | A scan is already running |
| `DISCOVERY_FAILED` | discoverPrinters | OS rejected `startDiscovery()` |
| `INVALID_ARGUMENT` | connect, sendEscPos | Missing or empty parameter |
| `INVALID_ADDRESS` | connect | Malformed MAC address |
| `CONNECTION_FAILED` | connect | Socket could not connect |
| `DISCONNECT_FAILED` | disconnect | Error while closing socket |
| `NOT_CONNECTED` | sendEscPos | No active connection |
| `WRITE_FAILED` | sendEscPos | I/O error writing to output stream |

---

## Testing Guidelines

### Unit tests (Kotlin)

- Mock `BluetoothAdapter` and `BluetoothDevice` using Mockito
- Test `BluetoothPrinterManager.connect()` with a mock socket that throws various `IOException` messages to validate error propagation
- Test `write()` failure path (auto-disconnect on I/O error)

### Integration / Manual tests

| Scenario | Expected |
|---|---|
| Bluetooth OFF → discoverPrinters | Rejects with `BLUETOOTH_DISABLED` |
| Deny BLUETOOTH_SCAN → discoverPrinters | Rejects with `PERMISSION_DENIED` |
| Valid address, printer ON → connect | Resolves (void) |
| Valid address, printer OFF → connect | Rejects with `CONNECTION_FAILED` |
| sendEscPos before connect | Rejects with `NOT_CONNECTED` |
| sendEscPos with invalid Base64 | Rejects with `INVALID_ARGUMENT` |
| Printer powered off mid-print | Rejects with `WRITE_FAILED` |
| discoverPrinters → scan completes | Resolves `{ devices: [...] }` |
| listPairedPrinters | Resolves instantly with bonded device list |

### Known limitations

- `discoverPrinters()` only finds **Classic Bluetooth** devices; BLE-only devices are excluded (ESC/POS printers are Classic BT)
- Discovery blocks the calling code for up to 12 seconds (the OS scan window); show a loading indicator
- A device that is paired but powered off will appear in `listPairedPrinters()` but `connect()` will fail
- `BluetoothSocket.isConnected` may briefly report `true` after the remote device disconnects; the error is surfaced on the next `sendEscPos()` call

---

## License

MIT © Posterita Ltd
