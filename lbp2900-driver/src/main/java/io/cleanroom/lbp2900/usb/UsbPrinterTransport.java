package io.cleanroom.lbp2900.usb;

import java.io.Closeable;
import java.io.IOException;

/**
 * Bidirectional USB Printer Class transport abstraction for Canon CAPT devices.
 * Decouples the CAPT v1.0 state machine from Android UsbDeviceConnection so the
 * protocol engine can run over real Android USB OTG hardware or loopback tests.
 */
public interface UsbPrinterTransport extends Closeable {

    /** Opens the USB interface and claims Bulk IN and Bulk OUT endpoints. */
    void open() throws IOException;

    /** Returns true if the transport is currently open and claimed. */
    boolean isOpen();

    /** Queries the IEEE-1284 Device ID string via USB Printer Class control request (0xA1 / 0x00). */
    Ieee1284DeviceId readDeviceId() throws IOException;

    /** Queries the 1-byte USB Printer Class port status register (0xA1 / 0x01). */
    int readPortStatus() throws IOException;

    /** Sends a USB Printer Class SOFT_RESET control transfer (0x21 / 0x02). */
    void softReset() throws IOException;

    /** Writes exact bytes to the USB Bulk OUT endpoint. */
    void writeBulk(byte[] data, int offset, int length, int timeoutMs) throws IOException;

    /**
     * Reads up to {@code maxLength} bytes from the USB Bulk IN endpoint.
     *
     * @return number of bytes read (may be 0 on short packet), or negative on timeout.
     */
    int readBulk(byte[] buffer, int offset, int maxLength, int timeoutMs) throws IOException;

    @Override
    void close() throws IOException;
}
