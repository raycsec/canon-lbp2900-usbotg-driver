package io.cleanroom.lbp2900.capt;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * Clean-room Hi-SCoA (High-Speed Smart Compression Architecture) raster band encoder
 * for Canon CAPT v1.0 monochrome laser engines (LBP2900 / LBP3000).
 *
 * <p>Encodes 1-bit monochrome scanlines (MSB = leftmost pixel, {@code 1} = black toner dot,
 * {@code 0} = white paper) into SCoA/Hi-SCoA byte-aligned command streams carried inside
 * {@code 0xC0A0} ({@code CAPT_PRINT_DATA}) packets, using:
 * <ul>
 *   <li>2-D vertical copy runs matching the immediately preceding scanline</li>
 *   <li>1-D horizontal byte repeat runs (solid white {@code 0x00} or solid black/pattern runs)</li>
 *   <li>Bounded literal byte runs for high-entropy halftone regions</li>
 *   <li>End-of-line (EOL) and End-of-band (EOB) markers</li>
 * </ul>
 *
 * <p>Also exposes {@link BandCompressionStrategy} so custom/external CUPS {@code rastertocapt}
 * compressors can be plugged in if desired.
 */
public final class HiScoaEncoder {

    public interface BandCompressionStrategy {
        /**
         * Compresses {@code lineCount} scanlines starting at {@code startLine} in {@code monoBuffer}
         * (each line is {@code bytesPerLine} bytes) into a single Hi-SCoA band payload.
         */
        byte[] encodeBand(byte[] monoBuffer, int startOffset, int bytesPerLine, int lineCount, byte[] prevLine);
    }

    // Standard SCoA / Hi-SCoA byte-stream control opcodes:
    //   0x00 .. 0x3F : Copy (N + 1) literal bytes from stream [1..64]
    //   0x40 .. 0x7F : Repeat next 1 byte (N - 0x40 + 2) times horizontally [2..65]
    //   0x80 .. 0xBF : Copy (N - 0x80 + 1) bytes vertically from previous scanline [1..64]
    //   0xC0         : Repeat rest of current scanline from previous scanline + EOL
    //   0xC1         : Fill rest of current scanline with 0x00 (white) + EOL
    //   0xC2, count  : Repeat entire previous scanline (count + 1) times [1..256]
    //   0xFF         : End-of-Band (EOB) marker
    public static final int OP_LITERAL_BASE  = 0x00;
    public static final int OP_HREPEAT_BASE  = 0x40;
    public static final int OP_VCOPY_BASE    = 0x80;
    public static final int OP_EOL_COPY_PREV = 0xC0;
    public static final int OP_EOL_WHITE     = 0xC1;
    public static final int OP_LINE_REPEAT   = 0xC2;
    public static final int OP_EOB           = 0xFF;

    private HiScoaEncoder() {}

    /**
     * Default built-in Hi-SCoA band encoder strategy.
     */
    public static final BandCompressionStrategy DEFAULT_STRATEGY = HiScoaEncoder::compressBand;

    /**
     * Default {@code 0xD0A4} Hi-SCoA decompression shift-table parameters for LBP2900 600-DPI bands.
     */
    public static byte[] buildDefaultD0A4Parameters(int bytesPerLine) {
        byte[] p = new byte[12];
        p[0] = 0x00;
        p[1] = 0x00;
        CaptPacketCodec.putU16LE(p, 2, bytesPerLine);
        p[4] = 0x03; // shift constant X
        p[5] = 0x05; // shift constant Y
        p[6] = 0x01;
        p[7] = 0x00;
        CaptPacketCodec.putU16LE(p, 8, bytesPerLine);
        p[10] = 0x00;
        p[11] = 0x00;
        return p;
    }

    /**
     * Compresses a band of {@code lineCount} monochrome scanlines.
     */
    public static byte[] compressBand(byte[] monoBuffer, int startOffset,
                                      int bytesPerLine, int lineCount, byte[] prevLineInOut) {
        if (bytesPerLine <= 0 || lineCount <= 0) return new byte[]{(byte) OP_EOB};
        byte[] prev = (prevLineInOut != null && prevLineInOut.length == bytesPerLine)
                ? prevLineInOut
                : new byte[bytesPerLine];

        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(128, bytesPerLine * 2));
        int row = 0;

        while (row < lineCount) {
            int rowOff = startOffset + row * bytesPerLine;

            // Check full-line vertical repeat across consecutive identical lines
            if (linesEqual(monoBuffer, rowOff, prev, 0, bytesPerLine)) {
                int repeatLines = 1;
                while (row + repeatLines < lineCount && repeatLines < 256) {
                    int nextOff = startOffset + (row + repeatLines) * bytesPerLine;
                    if (!linesEqual(monoBuffer, nextOff, prev, 0, bytesPerLine)) break;
                    repeatLines++;
                }
                if (repeatLines >= 2) {
                    out.write(OP_LINE_REPEAT);
                    out.write((repeatLines - 1) & 0xFF);
                    row += repeatLines;
                    continue;
                } else {
                    out.write(OP_EOL_COPY_PREV);
                    row++;
                    continue;
                }
            }

            // Check if entire line or trailing tail is all white (0x00)
            int nonZeroEnd = bytesPerLine;
            while (nonZeroEnd > 0 && monoBuffer[rowOff + nonZeroEnd - 1] == 0) {
                nonZeroEnd--;
            }

            if (nonZeroEnd == 0) {
                out.write(OP_EOL_WHITE);
                Arrays.fill(prev, (byte) 0);
                row++;
                continue;
            }

            // Encode active prefix [0 .. nonZeroEnd) using 2-D vcopy, 1-D hrepeat, and literals
            encodeLinePrefix(out, monoBuffer, rowOff, prev, nonZeroEnd);

            // Trailing white fill to end of scanline if shorter than bytesPerLine
            if (nonZeroEnd < bytesPerLine) {
                out.write(OP_EOL_WHITE);
            }

            System.arraycopy(monoBuffer, rowOff, prev, 0, bytesPerLine);
            row++;
        }

        out.write(OP_EOB);
        return out.toByteArray();
    }

    /**
     * Losslessly decodes a {@link #compressBand} stream back into raw 1-bit monochrome scanlines
     * for deterministic round-trip verification and protocol debugging.
     */
    public static byte[] decompressBandForVerification(byte[] compressed, int bytesPerLine,
                                                       int expectedLines, byte[] initialPrevLine) {
        byte[] out = new byte[bytesPerLine * expectedLines];
        byte[] prev = (initialPrevLine != null && initialPrevLine.length == bytesPerLine)
                ? initialPrevLine.clone()
                : new byte[bytesPerLine];

        int inPos = 0;
        int row = 0;
        int col = 0;

        while (inPos < compressed.length && row < expectedLines) {
            int op = compressed[inPos++] & 0xFF;
            if (op == OP_EOB) {
                break;
            } else if (op == OP_EOL_COPY_PREV) {
                int rem = bytesPerLine - col;
                if (rem > 0) {
                    System.arraycopy(prev, col, out, row * bytesPerLine + col, rem);
                }
                System.arraycopy(out, row * bytesPerLine, prev, 0, bytesPerLine);
                row++;
                col = 0;
            } else if (op == OP_EOL_WHITE) {
                int rem = bytesPerLine - col;
                if (rem > 0) {
                    Arrays.fill(out, row * bytesPerLine + col, (row + 1) * bytesPerLine, (byte) 0);
                }
                System.arraycopy(out, row * bytesPerLine, prev, 0, bytesPerLine);
                row++;
                col = 0;
            } else if (op == OP_LINE_REPEAT) {
                int count = (compressed[inPos++] & 0xFF) + 1;
                for (int r = 0; r < count && row < expectedLines; r++) {
                    System.arraycopy(prev, 0, out, row * bytesPerLine, bytesPerLine);
                    row++;
                }
                col = 0;
            } else if (op <= 0x3F) {
                int len = op + 1;
                System.arraycopy(compressed, inPos, out, row * bytesPerLine + col, len);
                inPos += len;
                col += len;
            } else if (op <= 0x7F) {
                int len = (op - OP_HREPEAT_BASE) + 2;
                byte val = compressed[inPos++];
                Arrays.fill(out, row * bytesPerLine + col, row * bytesPerLine + col + len, val);
                col += len;
            } else if (op <= 0xBF) {
                int len = (op - OP_VCOPY_BASE) + 1;
                System.arraycopy(prev, col, out, row * bytesPerLine + col, len);
                col += len;
            } else {
                throw new IllegalArgumentException("Unknown Hi-SCoA opcode: 0x" + Integer.toHexString(op));
            }

            if (col == bytesPerLine) {
                System.arraycopy(out, row * bytesPerLine, prev, 0, bytesPerLine);
                row++;
                col = 0;
            }
        }
        return out;
    }

    private static void encodeLinePrefix(ByteArrayOutputStream out, byte[] buf, int rowOff,
                                         byte[] prev, int limit) {
        int col = 0;
        while (col < limit) {
            // 1. Check vertical match against prev scanline
            int vLen = 0;
            while (col + vLen < limit && vLen < 64 && buf[rowOff + col + vLen] == prev[col + vLen]) {
                vLen++;
            }

            // 2. Check horizontal byte repeat
            byte curByte = buf[rowOff + col];
            int hLen = 1;
            while (col + hLen < limit && hLen < 65 && buf[rowOff + col + hLen] == curByte) {
                hLen++;
            }

            if (vLen >= 2 && vLen >= hLen) {
                out.write(OP_VCOPY_BASE + (vLen - 1));
                col += vLen;
            } else if (hLen >= 3) {
                out.write(OP_HREPEAT_BASE + (hLen - 2));
                out.write(curByte & 0xFF);
                col += hLen;
            } else {
                // Accumulate literal run up to 64 bytes until a profitable vcopy or hrepeat appears
                int litStart = col;
                int litLen = 0;
                while (col < limit && litLen < 64) {
                    int lookV = 0;
                    while (col + lookV < limit && lookV < 4 && buf[rowOff + col + lookV] == prev[col + lookV]) {
                        lookV++;
                    }
                    if (lookV >= 3 && litLen > 0) break;

                    byte b = buf[rowOff + col];
                    int lookH = 1;
                    while (col + lookH < limit && lookH < 4 && buf[rowOff + col + lookH] == b) {
                        lookH++;
                    }
                    if (lookH >= 4 && litLen > 0) break;

                    col++;
                    litLen++;
                }
                out.write(OP_LITERAL_BASE + (litLen - 1));
                out.write(buf, rowOff + litStart, litLen);
            }
        }
    }

    private static boolean linesEqual(byte[] a, int aOff, byte[] b, int bOff, int len) {
        for (int i = 0; i < len; i++) {
            if (a[aOff + i] != b[bOff + i]) return false;
        }
        return true;
    }
}
