package io.cleanroom.lbp2900.usb;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Clean-room Android USB OTG Host driver for Canon LBP2900 (VID 0x04A9, PID 0x2676).
 *
 * <p>Implements Android {@link UsbManager} discovery, runtime permission negotiation across
 * Android 5.0 through Android 15+, kernel {@code usblp} force-claim detach, IEEE-1284 control
 * requests, and 16 KB URB-chunked Bulk IN / Bulk OUT transfers.
 */
public final class AndroidUsbOtgDriver implements UsbPrinterTransport {

    public static final int CANON_VENDOR_ID = 0x04A9;       // 1193
    public static final int LBP2900_PRODUCT_ID = 0x2676;    // 9846
    public static final int LBP3000_PRODUCT_ID = 0x266A;    // 9834

    /** Maximum safe Linux usbfs bulk transfer slice on all Android kernels (16 KiB). */
    public static final int MAX_USBFS_BULK_CHUNK = 16 * 1024;

    // USB Printer Class 1.1 bRequest codes
    private static final int REQ_TYPE_CLASS_INTERFACE_IN = 0xA1;
    private static final int REQ_TYPE_CLASS_INTERFACE_OUT = 0x21;
    private static final int USB_PRINTER_GET_DEVICE_ID = 0x00;
    private static final int USB_PRINTER_GET_PORT_STATUS = 0x01;
    private static final int USB_PRINTER_SOFT_RESET = 0x02;

    public interface PermissionCallback {
        void onPermissionResult(UsbDevice device, boolean granted);
    }

    private final Context appContext;
    private final UsbManager usbManager;
    private final UsbDevice usbDevice;
    private final String permissionAction;

    private UsbDeviceConnection connection;
    private UsbInterface printerInterface;
    private UsbEndpoint bulkOutEndpoint;
    private UsbEndpoint bulkInEndpoint;

    public AndroidUsbOtgDriver(Context context, UsbDevice device) {
        if (context == null) throw new IllegalArgumentException("Context must not be null");
        if (device == null) throw new IllegalArgumentException("UsbDevice must not be null");
        this.appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        UsbManager mgr = (UsbManager) this.appContext.getSystemService(Context.USB_SERVICE);
        if (mgr == null) {
            throw new IllegalStateException("Android USB Host service (UsbManager) unavailable on device");
        }
        this.usbManager = mgr;
        this.usbDevice = device;
        this.permissionAction = this.appContext.getPackageName() + ".USB_PERMISSION_LBP2900";
    }

    /**
     * Scans the USB OTG bus for connected Canon LBP2900 / CAPT printers.
     */
    public static List<UsbDevice> findConnectedPrinters(Context context, boolean includeAllUsbClassPrinters) {
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        UsbManager manager = (UsbManager) app.getSystemService(Context.USB_SERVICE);
        List<UsbDevice> matches = new ArrayList<>();
        if (manager == null) return matches;

        HashMap<String, UsbDevice> devices = manager.getDeviceList();
        if (devices == null) return matches;

        for (UsbDevice dev : devices.values()) {
            if (isCanonLbp2900Device(dev)) {
                matches.add(dev);
            } else if (includeAllUsbClassPrinters && hasBidirectionalPrinterInterface(dev)) {
                matches.add(dev);
            }
        }
        return matches;
    }

    /**
     * Checks whether the USB descriptor matches Canon LBP2900 / LBP3000 hardware IDs.
     */
    public static boolean isCanonLbp2900Device(UsbDevice device) {
        if (device == null) return false;
        int vid = device.getVendorId();
        int pid = device.getProductId();
        if (vid == CANON_VENDOR_ID && (pid == LBP2900_PRODUCT_ID || pid == LBP3000_PRODUCT_ID)) {
            return true;
        }
        return vid == CANON_VENDOR_ID && hasBidirectionalPrinterInterface(device);
    }

    /**
     * Verifies that the UsbDevice exposes a USB Printer Class (0x07) interface with
     * both a Bulk OUT and a Bulk IN endpoint (required by Canon CAPT bidirectional handshake).
     */
    public static boolean hasBidirectionalPrinterInterface(UsbDevice device) {
        return findPrinterInterface(device) != null;
    }

    private static UsbInterface findPrinterInterface(UsbDevice device) {
        if (device == null) return null;
        int count = device.getInterfaceCount();
        for (int i = 0; i < count; i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf == null) continue;
            if (intf.getInterfaceClass() != UsbConstants.USB_CLASS_PRINTER) continue;
            boolean hasIn = false;
            boolean hasOut = false;
            for (int e = 0; e < intf.getEndpointCount(); e++) {
                UsbEndpoint ep = intf.getEndpoint(e);
                if (ep != null && ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) hasIn = true;
                    if (ep.getDirection() == UsbConstants.USB_DIR_OUT) hasOut = true;
                }
            }
            if (hasIn && hasOut) return intf;
        }
        return null;
    }

    public UsbDevice getUsbDevice() {
        return usbDevice;
    }

    public boolean hasPermission() {
        return usbManager.hasPermission(usbDevice);
    }

    /**
     * Requests Android USB OTG permission asynchronously.
     */
    public void requestPermissionAsync(final PermissionCallback callback) {
        if (usbManager.hasPermission(usbDevice)) {
            if (callback != null) callback.onPermissionResult(usbDevice, true);
            return;
        }

        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !permissionAction.equals(intent.getAction())) return;
                try {
                    appContext.unregisterReceiver(this);
                } catch (IllegalArgumentException ignored) {
                }
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        || usbManager.hasPermission(usbDevice);
                if (callback != null) callback.onPermissionResult(usbDevice, granted);
            }
        };

        IntentFilter filter = new IntentFilter(permissionAction);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            appContext.registerReceiver(receiver, filter);
        }

        Intent explicitIntent = new Intent(permissionAction).setPackage(appContext.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ requires explicit package + FLAG_MUTABLE so UsbService can populate EXTRA_PERMISSION_GRANTED
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        PendingIntent pi = PendingIntent.getBroadcast(appContext, 0, explicitIntent, flags);
        usbManager.requestPermission(usbDevice, pi);
    }

    /**
     * Requests USB permission synchronously from a background worker thread.
     * Must NOT be called on the Android main UI thread, or the permission BroadcastReceiver cannot fire.
     */
    public boolean requestPermissionBlocking(long timeoutMs) throws InterruptedException {
        if (usbManager.hasPermission(usbDevice)) return true;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean result = new AtomicBoolean(false);
        requestPermissionAsync((dev, granted) -> {
            result.set(granted);
            latch.countDown();
        });
        latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        return result.get() || usbManager.hasPermission(usbDevice);
    }

    @Override
    public synchronized void open() throws IOException {
        if (isOpen()) return;

        if (!usbManager.hasPermission(usbDevice)) {
            throw new IOException("USB permission not granted for device " + usbDevice.getDeviceName()
                    + " (VID=0x" + Integer.toHexString(usbDevice.getVendorId())
                    + ", PID=0x" + Integer.toHexString(usbDevice.getProductId()) + ")");
        }

        UsbInterface intf = findPrinterInterface(usbDevice);
        if (intf == null) {
            throw new IOException("No bidirectional USB Printer Class (0x07) interface found on device");
        }

        UsbEndpoint epOut = null;
        UsbEndpoint epIn = null;
        for (int i = 0; i < intf.getEndpointCount(); i++) {
            UsbEndpoint ep = intf.getEndpoint(i);
            if (ep != null && ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT && epOut == null) {
                    epOut = ep;
                } else if (ep.getDirection() == UsbConstants.USB_DIR_IN && epIn == null) {
                    epIn = ep;
                }
            }
        }
        if (epOut == null || epIn == null) {
            throw new IOException("Missing Bulk IN or Bulk OUT endpoint on printer interface");
        }

        UsbDeviceConnection conn = usbManager.openDevice(usbDevice);
        if (conn == null) {
            throw new IOException("UsbManager.openDevice() returned null");
        }

        // force=true detaches kernel usblp driver if bound by the Android kernel
        if (!conn.claimInterface(intf, true)) {
            conn.close();
            throw new IOException("Failed to claim USB Printer interface #" + intf.getId());
        }

        if (intf.getAlternateSetting() > 0) {
            conn.setInterface(intf);
        }

        this.connection = conn;
        this.printerInterface = intf;
        this.bulkOutEndpoint = epOut;
        this.bulkInEndpoint = epIn;
    }

    @Override
    public synchronized boolean isOpen() {
        return connection != null && printerInterface != null
                && bulkOutEndpoint != null && bulkInEndpoint != null;
    }

    @Override
    public synchronized Ieee1284DeviceId readDeviceId() throws IOException {
        ensureOpen();
        byte[] buf = new byte[1024];
        int intfId = printerInterface.getId();
        int alt = printerInterface.getAlternateSetting();
        int wIndex = (intfId << 8) | (alt & 0xFF);
        int n = connection.controlTransfer(
                REQ_TYPE_CLASS_INTERFACE_IN,
                USB_PRINTER_GET_DEVICE_ID,
                0,
                wIndex,
                buf,
                buf.length,
                2000
        );
        if (n <= 2) {
            // Some USB controllers expect interface index in low byte of wIndex
            n = connection.controlTransfer(
                    REQ_TYPE_CLASS_INTERFACE_IN,
                    USB_PRINTER_GET_DEVICE_ID,
                    0,
                    intfId,
                    buf,
                    buf.length,
                    2000
            );
        }
        if (n < 0) {
            throw new IOException("USB GET_DEVICE_ID controlTransfer failed: " + n);
        }
        return Ieee1284DeviceId.fromUsbControlBuffer(buf, n);
    }

    @Override
    public synchronized int readPortStatus() throws IOException {
        ensureOpen();
        byte[] status = new byte[1];
        int n = connection.controlTransfer(
                REQ_TYPE_CLASS_INTERFACE_IN,
                USB_PRINTER_GET_PORT_STATUS,
                0,
                printerInterface.getId(),
                status,
                1,
                1500
        );
        if (n < 1) {
            throw new IOException("USB GET_PORT_STATUS controlTransfer failed: " + n);
        }
        return status[0] & 0xFF;
    }

    @Override
    public synchronized void softReset() throws IOException {
        ensureOpen();
        int n = connection.controlTransfer(
                REQ_TYPE_CLASS_INTERFACE_OUT,
                USB_PRINTER_SOFT_RESET,
                0,
                printerInterface.getId(),
                null,
                0,
                2000
        );
        if (n < 0) {
            throw new IOException("USB SOFT_RESET controlTransfer failed: " + n);
        }
    }

    @Override
    public synchronized void writeBulk(byte[] data, int offset, int length, int timeoutMs) throws IOException {
        ensureOpen();
        int remaining = length;
        int cursor = offset;
        while (remaining > 0) {
            int chunk = Math.min(remaining, MAX_USBFS_BULK_CHUNK);
            int written = connection.bulkTransfer(bulkOutEndpoint, data, cursor, chunk, timeoutMs);
            if (written <= 0) {
                throw new IOException("USB Bulk OUT transfer failed or timed out (written=" + written
                        + ", offset=" + cursor + ", chunk=" + chunk + ")");
            }
            cursor += written;
            remaining -= written;
        }
    }

    @Override
    public synchronized int readBulk(byte[] buffer, int offset, int maxLength, int timeoutMs) throws IOException {
        ensureOpen();
        int cap = Math.min(maxLength, MAX_USBFS_BULK_CHUNK);
        return connection.bulkTransfer(bulkInEndpoint, buffer, offset, cap, timeoutMs);
    }

    private void ensureOpen() throws IOException {
        if (!isOpen()) {
            throw new IOException("AndroidUsbOtgDriver transport is not open");
        }
    }

    @Override
    public synchronized void close() {
        if (connection != null) {
            if (printerInterface != null) {
                try {
                    connection.releaseInterface(printerInterface);
                } catch (Exception ignored) {
                }
            }
            try {
                connection.close();
            } catch (Exception ignored) {
            }
        }
        connection = null;
        printerInterface = null;
        bulkOutEndpoint = null;
        bulkInEndpoint = null;
    }
}
