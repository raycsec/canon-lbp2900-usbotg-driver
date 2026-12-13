package io.cleanroom.lbp2900.capt;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import io.cleanroom.lbp2900.usb.Ieee1284DeviceId;
import io.cleanroom.lbp2900.usb.UsbPrinterTransport;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * Clean-room Canon LBP2900 / LBP3000 CAPT v1.0 Printer Driver.
 *
 * <p>Implements the bidirectional Canon CAPT v1.0 session handshake, per-page {@code 0xD0A9}
 * ({@code 0xD0A0}/{@code 0xD0A1}/{@code 0xD0A2}/{@code 0xD0A4}) setup, {@code 0xC0A0} Hi-SCoA
 * band streaming with {@code STATUS0_BUFFER_FULL} flow control, {@code 0xC0A4} / {@code 0xE0A7}
 * engine print trigger, and {@code 0xA0A8} extended-status page-counter convergence.
 */
public final class CanonLbp2900Driver implements Closeable {

    public interface ProgressListener {
        /**
         * Reports real-time job progression and status warnings (e.g., paper empty, warming up).
         */
        void onProgress(int currentPage, int totalPages, int bandsSent, CaptStatus latestStatus, String message);
    }

    private static final int IO_TIMEOUT_MS = 5000;

    // Documented CAPT v1.0 job-setup magic header (0xA2A0) and unit-reserve payload (0xE1A1)
    private static final byte[] JOB_SETUP_PAYLOAD = {
        0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00
    };
    private static final byte[] FIRE_ENABLE_PAYLOAD = {
        0x01, 0x00
    };

    private final UsbPrinterTransport transport;
    private HiScoaEncoder.BandCompressionStrategy compressionStrategy = HiScoaEncoder.DEFAULT_STRATEGY;
    private volatile boolean cancelled = false;

    public CanonLbp2900Driver(UsbPrinterTransport transport) {
        if (transport == null) throw new IllegalArgumentException("transport == null");
        this.transport = transport;
    }

    public UsbPrinterTransport getTransport() {
        return transport;
    }

    /**
     * Allows plugging in a custom Hi-SCoA compressor if needed; defaults to {@link HiScoaEncoder#DEFAULT_STRATEGY}.
     */
    public void setCompressionStrategy(HiScoaEncoder.BandCompressionStrategy strategy) {
        this.compressionStrategy = (strategy != null) ? strategy : HiScoaEncoder.DEFAULT_STRATEGY;
    }

    /** Signals an active print loop to abort cleanly at the next band/poll boundary. */
    public void cancelCurrentJob() {
        this.cancelled = true;
    }

    /**
     * Opens the underlying USB OTG transport and performs the initial {@code 0xA1A1} ({@code CAPT_IDENT})
     * and {@code 0xA0A8} ({@code CAPT_CHKXSTATUS}) handshake.
     */
    public CaptStatus connectAndHandshake() throws IOException {
        if (!transport.isOpen()) {
            transport.open();
        }
        // Drain any stale bytes lingering in the printer's USB Bulk IN FIFO
        drainStaleInput();
        // 0xA1A1: CAPT_IDENT capability query (4-byte request -> model capability response)
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_IDENT, null, IO_TIMEOUT_MS);
        return queryExtendedStatus();
    }

    /**
     * Reads the IEEE-1284 Device ID via USB control endpoint.
     */
    public Ieee1284DeviceId queryDeviceId() throws IOException {
        if (!transport.isOpen()) {
            transport.open();
        }
        return transport.readDeviceId();
    }

    /**
     * Queries {@code 0xA0A8} ({@code CAPT_CHKXSTATUS}) directly (`capt_get_xstatus_only` strategy)
     * so per-page progression counters and paper-empty bits are always fresh.
     */
    public CaptStatus queryExtendedStatus() throws IOException {
        byte[] reply = CaptPacketCodec.transact(transport, CaptConstants.CAPT_CHKXSTATUS, null, IO_TIMEOUT_MS);
        return CaptStatus.parse(reply);
    }

    /**
     * Queries {@code 0xE0A0} ({@code CAPT_CHKSTATUS}) basic 6-byte status (fast buffer-full check).
     */
    public CaptStatus queryBasicStatus() throws IOException {
        byte[] reply = CaptPacketCodec.transact(transport, CaptConstants.CAPT_CHKSTATUS, null, IO_TIMEOUT_MS);
        return CaptStatus.parse(reply);
    }

    /**
     * Prints a single Android {@link Bitmap} at 600 DPI.
     */
    public void printBitmap(Bitmap bitmap, CaptPrintConfig config, ProgressListener listener) throws Exception {
        printBitmaps(java.util.Collections.singletonList(bitmap), config, listener);
    }

    /**
     * Prints a multi-page list of {@link Bitmap} pages in a single continuous CAPT job.
     */
    public void printBitmaps(List<Bitmap> pages, CaptPrintConfig config, ProgressListener listener) throws Exception {
        if (pages == null || pages.isEmpty()) {
            throw new IllegalArgumentException("pages list must not be empty");
        }
        CaptPrintConfig cfg = (config != null) ? config : new CaptPrintConfig();
        cancelled = false;

        CaptStatus initStatus = connectAndHandshake();
        sendJobPrologue();

        int totalSheets = pages.size() * cfg.getCopies();
        int sheetNumber = 0;

        for (int pageIdx = 0; pageIdx < pages.size(); pageIdx++) {
            Bitmap pageBmp = pages.get(pageIdx);
            for (int copy = 0; copy < cfg.getCopies(); copy++) {
                checkNotCancelled();
                sheetNumber++;
                if (listener != null) {
                    listener.onProgress(sheetNumber, totalSheets, 0, initStatus,
                            "Preparing page " + sheetNumber + "/" + totalSheets);
                }
                printSinglePageBitmap(pageBmp, sheetNumber, totalSheets, cfg, listener);
            }
        }
    }

    /**
     * Prints an Android PDF file descriptor directly via Android SDK {@link PdfRenderer}
     * (Android 5.0+ native PDF engine, requiring zero external native .so libraries).
     */
    public void printPdf(ParcelFileDescriptor pdfFd, CaptPrintConfig config, ProgressListener listener)
            throws Exception {
        if (pdfFd == null) throw new IllegalArgumentException("pdfFd == null");
        CaptPrintConfig cfg = (config != null) ? config : new CaptPrintConfig();
        cancelled = false;

        try (PdfRenderer renderer = new PdfRenderer(pdfFd)) {
            int pageCount = renderer.getPageCount();
            if (pageCount <= 0) {
                throw new IOException("PDF document contains 0 pages");
            }

            CaptStatus initStatus = connectAndHandshake();
            sendJobPrologue();

            int totalSheets = pageCount * cfg.getCopies();
            int sheetNumber = 0;

            for (int i = 0; i < pageCount; i++) {
                checkNotCancelled();
                try (PdfRenderer.Page pdfPage = renderer.openPage(i)) {
                    // Render at 300 DPI intermediate bitmap (~16 MB ARGB_8888 for A4), then
                    // band-upsample + halftone at 600 DPI to combine crisp typography with safe RAM usage.
                    int renderW = Math.max(1, (pdfPage.getWidth() * 300) / 72);
                    int renderH = Math.max(1, (pdfPage.getHeight() * 300) / 72);
                    Bitmap pageBmp = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888);
                    try {
                        pageBmp.eraseColor(Color.WHITE);
                        pdfPage.render(pageBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                        for (int copy = 0; copy < cfg.getCopies(); copy++) {
                            checkNotCancelled();
                            sheetNumber++;
                            if (listener != null) {
                                listener.onProgress(sheetNumber, totalSheets, 0, initStatus,
                                        "Rendering PDF page " + (i + 1) + "/" + pageCount);
                            }
                            printSinglePageBitmap(pageBmp, sheetNumber, totalSheets, cfg, listener);
                        }
                    } finally {
                        pageBmp.recycle();
                    }
                }
            }
        }
    }

    /**
     * Streams a pre-encoded raw CAPT packet stream (for example generated by an external
     * CUPS {@code rastertocapt} filter) over USB OTG with full bidirectional status synchronization.
     */
    public void printRawCaptStream(InputStream captStream, ProgressListener listener) throws Exception {
        if (captStream == null) throw new IllegalArgumentException("captStream == null");
        cancelled = false;
        if (!transport.isOpen()) {
            transport.open();
        }
        drainStaleInput();

        byte[] header = new byte[4];
        int packetsSent = 0;
        while (readFullyOrEof(captStream, header) == 4) {
            checkNotCancelled();
            int opcode = CaptPacketCodec.getU16LE(header, 0);
            int totalLen = CaptPacketCodec.getU16LE(header, 2);
            if (totalLen < 4) {
                throw new IOException("Malformed CAPT packet length " + totalLen + " for opcode 0x" + Integer.toHexString(opcode));
            }
            byte[] payload = new byte[totalLen - 4];
            if (payload.length > 0 && readFullyOrEof(captStream, payload) != payload.length) {
                throw new IOException("Truncated CAPT packet payload");
            }

            if (opcode == CaptConstants.CAPT_PRINT_DATA) {
                waitUntilBufferAvailable(listener, 1, 1, packetsSent);
                CaptPacketCodec.sendNoReply(transport, opcode, payload, IO_TIMEOUT_MS);
            } else if (opcode == CaptConstants.CAPT_SET_PARMS || opcode == CaptConstants.CAPT_PRINT_DATA_END) {
                CaptPacketCodec.sendNoReply(transport, opcode, payload, IO_TIMEOUT_MS);
            } else {
                byte[] reply = CaptPacketCodec.transact(transport, opcode, payload, IO_TIMEOUT_MS);
                if (listener != null && (opcode == CaptConstants.CAPT_CHKXSTATUS || opcode == CaptConstants.CAPT_CHKSTATUS)) {
                    listener.onProgress(1, 1, packetsSent, CaptStatus.parse(reply), "CAPT command 0x" + Integer.toHexString(opcode));
                }
            }
            packetsSent++;
        }
    }

    private void sendJobPrologue() throws IOException, InterruptedException {
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_IEEE1284_EN, null, IO_TIMEOUT_MS);
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_JOB_SETUP, JOB_SETUP_PAYLOAD, IO_TIMEOUT_MS);
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_RESERVE_UNIT, null, IO_TIMEOUT_MS);
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_START_1, null, IO_TIMEOUT_MS);
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_START_2, null, IO_TIMEOUT_MS);
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_START_3, null, IO_TIMEOUT_MS);
        waitForPrinterReady(null, 0, 0);
    }

    private void printSinglePageBitmap(final Bitmap bitmap, final int pageNumber, final int totalPages,
                                       final CaptPrintConfig cfg, final ProgressListener listener) throws Exception {
        CaptStatus preStatus = waitForPrinterReady(listener, pageNumber, totalPages);
        int baseOutCount = preStatus.getPageOut();

        // 1. Page start handshake (0xE0A5) + Page/Hi-SCoA parameters (0xD0A9 container)
        byte[] pageNumPayload = new byte[2];
        CaptPacketCodec.putU16LE(pageNumPayload, 0, pageNumber);
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_START_PAGE, pageNumPayload, IO_TIMEOUT_MS);

        byte[] d0a9Payload = buildPageParameterBlock(cfg, pageNumber);
        CaptPacketCodec.sendNoReply(transport, CaptConstants.CAPT_SET_PARMS, d0a9Payload, IO_TIMEOUT_MS);

        // 2. Band-by-band 600-DPI halftoning -> Hi-SCoA compression -> 0xC0A0 Bulk OUT streaming
        final byte[] prevLine = new byte[cfg.getPaperSize().getBytesPerLine()];
        final int[] bandsCounter = {0};

        MonochromeRasterizer.rasterizeBitmapInBands(bitmap, cfg, (bandIdx, startY, lineCount, packedMonoBand) -> {
            checkNotCancelled();
            byte[] compressed = compressionStrategy.encodeBand(
                    packedMonoBand, 0, cfg.getPaperSize().getBytesPerLine(), lineCount, prevLine
            );

            // Split if an extreme uncompressible band ever exceeds 65500-byte 0xC0A0 frame cap
            int offset = 0;
            while (offset < compressed.length) {
                int sliceLen = Math.min(CaptConstants.MAX_DATA_PACKET_PAYLOAD, compressed.length - offset);
                byte[] slice;
                if (offset == 0 && sliceLen == compressed.length) {
                    slice = compressed;
                } else {
                    slice = new byte[sliceLen];
                    System.arraycopy(compressed, offset, slice, 0, sliceLen);
                }

                // Poll buffer status periodically so we never overflow LBP2900's 2 MB internal RAM
                if ((bandsCounter[0] & 0x07) == 0) {
                    waitUntilBufferAvailable(listener, pageNumber, totalPages, bandsCounter[0]);
                }

                CaptPacketCodec.sendNoReply(transport, CaptConstants.CAPT_PRINT_DATA, slice, IO_TIMEOUT_MS);
                bandsCounter[0]++;
                offset += sliceLen;
            }

            if (listener != null && (bandIdx % 12 == 0)) {
                listener.onProgress(pageNumber, totalPages, bandsCounter[0], preStatus,
                        "Streaming page " + pageNumber + " band " + (bandIdx + 1));
            }
        });

        // 3. End of raster upload (0xC0A4), wait buffer ready, trigger laser engine (0xE0A7 -> 0x0001)
        CaptPacketCodec.sendNoReply(transport, CaptConstants.CAPT_PRINT_DATA_END, null, IO_TIMEOUT_MS);
        waitForPrinterReady(listener, pageNumber, totalPages);
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_FIRE, FIRE_ENABLE_PAYLOAD, IO_TIMEOUT_MS);

        // 4. Wait until extended status (0xA0A8) confirms sheet delivery & notify 0xE0A9
        CaptStatus doneStatus = waitForPageDelivery(baseOutCount, pageNumber, totalPages, listener);
        CaptPacketCodec.transact(transport, CaptConstants.CAPT_PAGE_END, pageNumPayload, IO_TIMEOUT_MS);

        if (listener != null) {
            listener.onProgress(pageNumber, totalPages, bandsCounter[0], doneStatus,
                    "Completed page " + pageNumber + "/" + totalPages);
        }
    }

    /**
     * Constructs the {@code 0xD0A9} ({@code CAPT_SET_PARMS}) multi-record payload containing:
     * <ul>
     *   <li>{@code 0xD0A0}: Paper code, physical sheet dimensions, and 600-DPI printable raster dimensions</li>
     *   <li>{@code 0xD0A1}: Margins, toner density (1..5), and toner-save flag</li>
     *   <li>{@code 0xD0A2}: 600-DPI monochrome engine mode flags</li>
     *   <li>{@code 0xD0A4}: Hi-SCoA decoder line-width & shift constants</li>
     * </ul>
     */
    public static byte[] buildPageParameterBlock(CaptPrintConfig cfg, int pageNumber) {
        CaptPaperSize paper = cfg.getPaperSize();
        ByteArrayOutputStream container = new ByteArrayOutputStream(96);

        // 0xD0A0: Paper & Image Format (28-byte payload)
        byte[] d0a0 = new byte[28];
        CaptPacketCodec.putU16LE(d0a0, 0, 0x0000); // Model parameter index (LBP2900/3000 = 0)
        d0a0[2] = (byte) paper.getPaperCode();
        d0a0[3] = 0x01; // Auto / Main paper tray
        CaptPacketCodec.putU16LE(d0a0, 4, pageNumber);
        CaptPacketCodec.putU16LE(d0a0, 6, CaptConstants.ENGINE_DPI);
        CaptPacketCodec.putU16LE(d0a0, 8, CaptConstants.ENGINE_DPI);
        CaptPacketCodec.putU16LE(d0a0, 10, paper.getBytesPerLine());
        CaptPacketCodec.putU16LE(d0a0, 12, paper.getPrintableWidthPx());
        CaptPacketCodec.putU16LE(d0a0, 14, paper.getPrintableHeightPx());
        CaptPacketCodec.putU16LE(d0a0, 16, paper.getPhysicalWidthPx());
        CaptPacketCodec.putU16LE(d0a0, 18, paper.getPhysicalHeightPx());
        CaptPacketCodec.putU16LE(d0a0, 20, paper.getMarginLeftPx());
        CaptPacketCodec.putU16LE(d0a0, 22, paper.getMarginTopPx());
        CaptPacketCodec.putU16LE(d0a0, 24, cfg.getLinesPerBand());
        CaptPacketCodec.putU16LE(d0a0, 26, 0x0001);
        CaptPacketCodec.writeSubCommand(container, CaptConstants.CAPT_PAGE_PARM_0, d0a0);

        // 0xD0A1: Toner density & economy settings (8-byte payload)
        byte[] d0a1 = new byte[8];
        d0a1[0] = (byte) cfg.getTonerDensity();
        d0a1[1] = (byte) (cfg.isTonerSave() ? 0x01 : 0x00);
        d0a1[2] = 0x01; // Plain paper media type
        d0a1[3] = 0x00;
        CaptPacketCodec.putU16LE(d0a1, 4, paper.getMarginLeftPx());
        CaptPacketCodec.putU16LE(d0a1, 6, paper.getMarginTopPx());
        CaptPacketCodec.writeSubCommand(container, CaptConstants.CAPT_PAGE_PARM_1, d0a1);

        // 0xD0A2: Engine mode flags (4-byte payload)
        byte[] d0a2 = new byte[]{0x01, 0x00, 0x00, 0x00};
        CaptPacketCodec.writeSubCommand(container, CaptConstants.CAPT_PAGE_PARM_2, d0a2);

        // 0xD0A4: Hi-SCoA decompression parameters
        byte[] d0a4 = HiScoaEncoder.buildDefaultD0A4Parameters(paper.getBytesPerLine());
        CaptPacketCodec.writeSubCommand(container, CaptConstants.CAPT_HISCOA_PARMS, d0a4);

        return container.toByteArray();
    }

    private CaptStatus waitUntilBufferAvailable(ProgressListener listener, int page, int total, int bandsSent)
            throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + CaptConstants.WAIT_READY_TIMEOUT_MS;
        while (true) {
            checkNotCancelled();
            CaptStatus st = queryBasicStatus();
            if (st.isFatalError() || st.isDoorOpenOrJam()) {
                throw new IOException("Printer hardware fault (cover open, jam, or fatal): " + st);
            }
            if (!st.isBufferFull()) {
                return st;
            }
            if (listener != null) {
                listener.onProgress(page, total, bandsSent, st, "Printer buffer full, throttling USB stream");
            }
            if (System.currentTimeMillis() >= deadline) {
                throw new IOException("Timed out waiting for LBP2900 RAM buffer availability: " + st);
            }
            Thread.sleep(CaptConstants.POLL_INTERVAL_MS);
        }
    }

    private CaptStatus waitForPrinterReady(ProgressListener listener, int page, int total)
            throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + CaptConstants.WAIT_READY_TIMEOUT_MS;
        while (true) {
            checkNotCancelled();
            CaptStatus st = queryExtendedStatus();
            if (st.isFatalError()) {
                throw new IOException("Printer reported fatal error: " + st);
            }
            if (st.isDoorOpenOrJam()) {
                throw new IOException("Printer cover open or paper jam: " + st);
            }
            if (st.isPaperOut()) {
                if (listener != null) {
                    listener.onProgress(page, total, 0, st, "Out of paper - load paper in LBP2900 tray");
                }
                // Extend deadline briefly while user loads paper, up to bounded cap
            } else if (st.isReadyForData()) {
                return st;
            }
            if (System.currentTimeMillis() >= deadline) {
                if (st.isPaperOut()) {
                    throw new IOException("Printer out of paper: " + st);
                }
                throw new IOException("Timed out waiting for printer ready state: " + st);
            }
            Thread.sleep(CaptConstants.POLL_INTERVAL_MS);
        }
    }

    private CaptStatus waitForPageDelivery(int previousOutCount, int page, int total, ProgressListener listener)
            throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + CaptConstants.WAIT_PAGE_OUT_TIMEOUT_MS;
        CaptStatus last = null;
        while (System.currentTimeMillis() < deadline) {
            checkNotCancelled();
            last = queryExtendedStatus();
            if (last.isFatalError() || last.isDoorOpenOrJam()) {
                throw new IOException("Printer error during sheet feed: " + last);
            }
            if (last.isPaperOut()) {
                if (listener != null) {
                    listener.onProgress(page, total, 0, last, "Out of paper during print feed");
                }
            } else if (last.getPageOut() > previousOutCount
                    || last.getPageCompleted() >= page
                    || (last.isReadyForData() && (last.getStatus0() & CaptConstants.STATUS0_PRINTING) == 0)) {
                return last;
            }
            Thread.sleep(CaptConstants.POLL_INTERVAL_MS);
        }
        return last != null ? last : queryExtendedStatus();
    }

    private void drainStaleInput() {
        byte[] discard = new byte[512];
        try {
            for (int i = 0; i < 4; i++) {
                int n = transport.readBulk(discard, 0, discard.length, 40);
                if (n <= 0) break;
            }
        } catch (IOException ignored) {
        }
    }

    private void checkNotCancelled() throws IOException {
        if (cancelled || Thread.currentThread().isInterrupted()) {
            throw new IOException("Print job cancelled");
        }
    }

    private static int readFullyOrEof(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) return total;
            total += n;
        }
        return total;
    }

    @Override
    public void close() throws IOException {
        transport.close();
    }
}
