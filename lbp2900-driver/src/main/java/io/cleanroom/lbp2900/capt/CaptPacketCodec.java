package io.cleanroom.lbp2900.capt;

import io.cleanroom.lbp2900.usb.UsbPrinterTransport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * Encodes and decodes 4-byte framed Canon CAPT v1.0 packets over {@link UsbPrinterTransport}.
 */
public final class CaptPacketCodec {

    private CaptPacketCodec() {}

    /**
     * Builds a framed CAPT packet: {@code [op_lo, op_hi, len_lo, len_hi, payload...]}.
     */
    public static byte[] encodePacket(int opcode, byte[] payload) {
        int payloadLen = (payload == null) ? 0 : payload.length;
        int totalLen = 4 + payloadLen;
        if (totalLen > 0xFFFF) {
            throw new IllegalArgumentException("CAPT packet exceeds 65535-byte 16-bit frame limit: " + totalLen);
        }
        byte[] frame = new byte[totalLen];
        frame[0] = (byte) (opcode & 0xFF);
        frame[1] = (byte) ((opcode >>> 8) & 0xFF);
        frame[2] = (byte) (totalLen & 0xFF);
        frame[3] = (byte) ((totalLen >>> 8) & 0xFF);
        if (payloadLen > 0) {
            System.arraycopy(payload, 0, frame, 4, payloadLen);
        }
        return frame;
    }

    /**
     * Builds a sub-command record embedded inside a {@code 0xD0A9} ({@code CAPT_SET_PARMS}) container.
     */
    public static void writeSubCommand(ByteArrayOutputStream out, int subOpcode, byte[] subPayload) {
        byte[] packet = encodePacket(subOpcode, subPayload);
        out.write(packet, 0, packet.length);
    }

    public static void putU16LE(byte[] buf, int offset, int value) {
        buf[offset] = (byte) (value & 0xFF);
        buf[offset + 1] = (byte) ((value >>> 8) & 0xFF);
    }

    public static int getU16LE(byte[] buf, int offset) {
        if (offset + 1 >= buf.length) return 0;
        return (buf[offset] & 0xFF) | ((buf[offset + 1] & 0xFF) << 8);
    }

    /**
     * Sends a command packet and reads back the full printer response packet.
     * Note: On Canon LBP2900 hardware, failing to drain the Bulk IN reply to a status or
     * handshake command stalls the printer controller until power-cycled.
     */
    public static byte[] transact(UsbPrinterTransport transport, int opcode, byte[] payload, int timeoutMs)
            throws IOException {
        byte[] req = encodePacket(opcode, payload);
        transport.writeBulk(req, 0, req.length, timeoutMs);
        return readResponsePacket(transport, timeoutMs);
    }

    /**
     * Sends a fire-and-forget data command (such as {@code 0xD0A9}, {@code 0xC0A0}, {@code 0xC0A4})
     * that produces no immediate Bulk IN response frame.
     */
    public static void sendNoReply(UsbPrinterTransport transport, int opcode, byte[] payload, int timeoutMs)
            throws IOException {
        byte[] req = encodePacket(opcode, payload);
        transport.writeBulk(req, 0, req.length, timeoutMs);
    }

    /**
     * Reads a complete CAPT response frame from Bulk IN.
     * First reads at least 6 bytes (header + 2-byte status word), inspects the 16-bit LE total
     * length at bytes [2..3], and reads any remaining bytes until {@code totalLen} is satisfied.
     */
    public static byte[] readResponsePacket(UsbPrinterTransport transport, int timeoutMs) throws IOException {
        byte[] scratch = new byte[4096];
        ByteArrayOutputStream acc = new ByteArrayOutputStream(64);
        long deadline = System.currentTimeMillis() + timeoutMs;
        int expectedLen = -1;

        while (System.currentTimeMillis() < deadline) {
            int remainingTime = (int) Math.max(100L, deadline - System.currentTimeMillis());
            int readTarget = (expectedLen < 0) ? 64 : Math.min(scratch.length, expectedLen - acc.size());
            if (readTarget <= 0) break;

            int n = transport.readBulk(scratch, 0, readTarget, remainingTime);
            if (n > 0) {
                acc.write(scratch, 0, n);
                if (expectedLen < 0 && acc.size() >= 4) {
                    byte[] cur = acc.toByteArray();
                    expectedLen = getU16LE(cur, 2);
                    if (expectedLen < 4 || expectedLen > 16384) {
                        // Fallback if printer returned raw status bytes
                        return cur;
                    }
                }
                if (expectedLen > 0 && acc.size() >= expectedLen) {
                    byte[] full = acc.toByteArray();
                    return full.length == expectedLen ? full : Arrays.copyOf(full, expectedLen);
                }
            }
        }
        if (acc.size() == 0) {
            throw new IOException("Timed out waiting for CAPT Bulk IN response (" + timeoutMs + " ms)");
        }
        return acc.toByteArray();
    }
}
