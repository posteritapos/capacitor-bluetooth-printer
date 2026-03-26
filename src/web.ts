import { WebPlugin } from '@capacitor/core';

import type {
  BluetoothPermissionsStatus,
  BluetoothPrinterPlugin,
  ConnectOptions,
  DiscoverPrintersResult,
  ListPairedPrintersResult,
  SendEscPosOptions,
} from './definitions';

/**
 * Web/iOS stub for the BluetoothPrinter plugin.
 *
 * This plugin targets Android only. Every method throws `UnavailableException`
 * on platforms other than Android, which is the Capacitor convention for
 * platform-specific plugins.
 */
export class BluetoothPrinterWeb
  extends WebPlugin
  implements BluetoothPrinterPlugin
{
  async checkPermissions(): Promise<BluetoothPermissionsStatus> {
    throw this.unimplemented(
      'BluetoothPrinter is only available on Android.',
    );
  }

  async requestPermissions(): Promise<BluetoothPermissionsStatus> {
    throw this.unimplemented(
      'BluetoothPrinter is only available on Android.',
    );
  }

  async discoverPrinters(): Promise<DiscoverPrintersResult> {
    throw this.unimplemented(
      'BluetoothPrinter is only available on Android.',
    );
  }

  async listPairedPrinters(): Promise<ListPairedPrintersResult> {
    throw this.unimplemented(
      'BluetoothPrinter is only available on Android.',
    );
  }

  async connect(_options: ConnectOptions): Promise<void> {
    throw this.unimplemented(
      'BluetoothPrinter is only available on Android.',
    );
  }

  async disconnect(): Promise<void> {
    throw this.unimplemented(
      'BluetoothPrinter is only available on Android.',
    );
  }

  async sendEscPos(_options: SendEscPosOptions): Promise<void> {
    throw this.unimplemented(
      'BluetoothPrinter is only available on Android.',
    );
  }
}
