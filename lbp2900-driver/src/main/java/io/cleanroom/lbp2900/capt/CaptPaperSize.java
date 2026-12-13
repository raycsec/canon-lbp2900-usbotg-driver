package io.cleanroom.lbp2900.capt;

/**
 * Standard Canon LBP2900 paper geometries at 600 DPI.
 *
 * <p>Printable width {@code printableWidthPx} is aligned to 32 pixels (4 bytes) with ~5 mm
 * hardware margins so scanlines pack cleanly and never overflow the LBP2900 drum width
 * (overflowing raster length causes the classic blank-page + red-LED stall).
 */
public enum CaptPaperSize {

    A4       (0x02, 4960, 7016, 4736, 6784, 112, 116),
    LETTER   (0x03, 5100, 6600, 4864, 6368, 118, 116),
    LEGAL    (0x04, 5100, 8400, 4864, 8160, 118, 120),
    EXECUTIVE(0x05, 4350, 6300, 4128, 6064, 111, 118),
    B5_JIS   (0x08, 4298, 6070, 4064, 5840, 117, 115),
    A5       (0x09, 3496, 4960, 3264, 4728, 116, 116);

    private final int paperCode;
    private final int physicalWidthPx;
    private final int physicalHeightPx;
    private final int printableWidthPx;
    private final int printableHeightPx;
    private final int marginLeftPx;
    private final int marginTopPx;

    CaptPaperSize(int paperCode,
                  int physicalWidthPx, int physicalHeightPx,
                  int printableWidthPx, int printableHeightPx,
                  int marginLeftPx, int marginTopPx) {
        this.paperCode = paperCode;
        this.physicalWidthPx = physicalWidthPx;
        this.physicalHeightPx = physicalHeightPx;
        this.printableWidthPx = printableWidthPx;
        this.printableHeightPx = printableHeightPx;
        this.marginLeftPx = marginLeftPx;
        this.marginTopPx = marginTopPx;
    }

    public int getPaperCode() { return paperCode; }
    public int getPhysicalWidthPx() { return physicalWidthPx; }
    public int getPhysicalHeightPx() { return physicalHeightPx; }
    public int getPrintableWidthPx() { return printableWidthPx; }
    public int getPrintableHeightPx() { return printableHeightPx; }
    public int getBytesPerLine() { return printableWidthPx / 8; }
    public int getMarginLeftPx() { return marginLeftPx; }
    public int getMarginTopPx() { return marginTopPx; }
}
