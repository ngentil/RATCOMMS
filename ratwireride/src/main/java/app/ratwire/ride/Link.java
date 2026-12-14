package app.ratwire.ride;

import java.io.IOException;

/** A byte pipe to a board: the USB cable (UsbSerial) or Bluetooth (BleLink). */
interface Link {
    void write(byte[] b, int len) throws IOException;
    /** Reads what's available within timeout ms. Returns bytes read (0 on timeout). */
    int read(byte[] dst, int timeout) throws IOException;
}
