import { registerPlugin } from '@capacitor/core';

import type { BluetoothPrinterPlugin } from './definitions';

/**
 * The BluetoothPrinter Capacitor plugin.
 *
 * Android-only: iOS and web will throw `UnavailableException` on every call.
 *
 * @example
 * ```typescript
 * import { BluetoothPrinter } from '@posterita/capacitor-bluetooth-printer';
 *
 * const { devices } = await BluetoothPrinter.listPairedPrinters();
 * await BluetoothPrinter.connect({ address: devices[0].address });
 * await BluetoothPrinter.sendEscPos({ data: myBase64EscPosData });
 * await BluetoothPrinter.disconnect();
 * ```
 */
const BluetoothPrinter = registerPlugin<BluetoothPrinterPlugin>(
  'BluetoothPrinter',
  {
    // On non-Android platforms the web stub is loaded, which throws
    // UnavailableException for every method call.
    web: () =>
      import('./web').then((module) => new module.BluetoothPrinterWeb()),
  },
);

export * from './definitions';
export { BluetoothPrinter };
