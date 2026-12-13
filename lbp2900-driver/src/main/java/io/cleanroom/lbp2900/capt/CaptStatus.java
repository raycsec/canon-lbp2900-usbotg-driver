package io.cleanroom.lbp2900.capt;

/**
 * Decoded Canon LBP2900 status snapshot from {@code 0xE0A0} (basic 6-byte status) or
 * {@code 0xA0A8} (extended status with per-page progression counters at bytes 14..21).
 *
 * <p>Always polling {@code 0xA0A8} ({@code capt_get_xstatus_only} strategy) avoids the classic
 * LBP2900 end-of-page hang where {@code XSTATUS_CHNG} is never asserted by the firmware.
 */
public final class CaptStatus {

    private final int replyOpcode;
    private final int status0;
    private final int status1;
    private final int pageDecoding;
    private final int pagePrinting;
    private final int pageOut;
    private final int pageCompleted;
    private final byte[] rawPacket;

    private CaptStatus(int replyOpcode, int status0, int status1,
                       int pageDecoding, int pagePrinting, int pageOut, int pageCompleted,
                       byte[] rawPacket) {
        this.replyOpcode = replyOpcode;
        this.status0 = status0;
        this.status1 = status1;
        this.pageDecoding = pageDecoding;
        this.pagePrinting = pagePrinting;
        this.pageOut = pageOut;
        this.pageCompleted = pageCompleted;
        this.rawPacket = rawPacket != null ? rawPacket.clone() : new byte[0];
    }

    public static CaptStatus parse(byte[] packet) {
        if (packet == null || packet.length < 6) {
            return new CaptStatus(0, CaptConstants.STATUS0_NOT_READY, 0, 0, 0, 0, 0, packet);
        }
        int op = CaptPacketCodec.getU16LE(packet, 0);
        int s0 = CaptPacketCodec.getU16LE(packet, 4);
        int s1 = packet.length >= 8 ? CaptPacketCodec.getU16LE(packet, 6) : 0;

        // Extended status (0xA0A8) carries 16-bit LE page counters at bytes 14..21:
        // [14..15] = page_decoding, [16..17] = page_printing, [18..19] = page_out, [20..21] = page_completed
        int dec = packet.length >= 16 ? CaptPacketCodec.getU16LE(packet, 14) : 0;
        int prn = packet.length >= 18 ? CaptPacketCodec.getU16LE(packet, 16) : 0;
        int out = packet.length >= 20 ? CaptPacketCodec.getU16LE(packet, 18) : 0;
        int cmp = packet.length >= 22 ? CaptPacketCodec.getU16LE(packet, 20) : 0;

        return new CaptStatus(op, s0, s1, dec, prn, out, cmp, packet);
    }

    public int getReplyOpcode() { return replyOpcode; }
    public int getStatus0() { return status0; }
    public int getStatus1() { return status1; }
    public int getPageDecoding() { return pageDecoding; }
    public int getPagePrinting() { return pagePrinting; }
    public int getPageOut() { return pageOut; }
    public int getPageCompleted() { return pageCompleted; }
    public byte[] getRawPacket() { return rawPacket.clone(); }

    public boolean isBufferFull() {
        return (status0 & CaptConstants.STATUS0_BUFFER_FULL) != 0;
    }

    public boolean isPaperOut() {
        return (status0 & CaptConstants.STATUS0_NO_PAPER) != 0
                || (status1 & CaptConstants.STATUS1_PAPER_OUT) != 0;
    }

    public boolean isDoorOpenOrJam() {
        return (status0 & CaptConstants.STATUS0_JAM_OR_DOOR) != 0;
    }

    public boolean isFatalError() {
        return (status0 & CaptConstants.STATUS0_FATAL_ERR) != 0;
    }

    public boolean isWarmingUp() {
        return (status1 & CaptConstants.STATUS1_WARMING_UP) != 0;
    }

    public boolean isButtonWait() {
        return (status1 & CaptConstants.STATUS1_BUTTON_WAIT) != 0;
    }

    /**
     * Returns true when the printer can accept the next CAPT command or raster band packet.
     */
    public boolean isReadyForData() {
        return !isFatalError()
                && !isDoorOpenOrJam()
                && !isPaperOut()
                && !isBufferFull()
                && (status0 & CaptConstants.STATUS0_NOT_READY) == 0;
    }

    @Override
    public String toString() {
        return String.format(
                "CaptStatus{op=0x%04X, s0=0x%04X, s1=0x%04X, pages=%d/%d/%d/%d, ready=%s, paperOut=%s, bufFull=%s}",
                replyOpcode, status0, status1,
                pageDecoding, pagePrinting, pageOut, pageCompleted,
                isReadyForData(), isPaperOut(), isBufferFull()
        );
    }
}
