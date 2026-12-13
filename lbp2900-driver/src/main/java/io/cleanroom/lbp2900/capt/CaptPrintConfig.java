package io.cleanroom.lbp2900.capt;

/**
 * Job configuration parameters for Canon LBP2900 printing.
 */
public final class CaptPrintConfig {

    public enum HalftoneMode {
        /** Best for pure text, PDFs, barcodes, and scanned documents. */
        ADAPTIVE_THRESHOLD,
        /** Best for photographs and shaded illustrations. */
        FLOYD_STEINBERG,
        /** Fast 8x8 Bayer ordered halftoning for mixed business graphics. */
        BAYER_8X8
    }

    public enum FitMode {
        /** Scale proportionally to fit inside printable area, centered. */
        FIT_CENTER,
        /** Fill printable width, cropping excess bottom if taller than page. */
        FIT_WIDTH
    }

    private CaptPaperSize paperSize = CaptPaperSize.A4;
    private HalftoneMode halftoneMode = HalftoneMode.FLOYD_STEINBERG;
    private FitMode fitMode = FitMode.FIT_CENTER;
    private int copies = 1;
    private int tonerDensity = 3; // 1 (light) .. 5 (dark), 3 = factory nominal
    private boolean tonerSave = false;
    private int thresholdLuma = 160; // 0..255 cutoff for ADAPTIVE_THRESHOLD
    private int linesPerBand = CaptConstants.BAND_LINES_DEFAULT;

    public CaptPaperSize getPaperSize() { return paperSize; }
    public CaptPrintConfig setPaperSize(CaptPaperSize paperSize) {
        if (paperSize == null) throw new IllegalArgumentException("paperSize == null");
        this.paperSize = paperSize;
        return this;
    }

    public HalftoneMode getHalftoneMode() { return halftoneMode; }
    public CaptPrintConfig setHalftoneMode(HalftoneMode halftoneMode) {
        if (halftoneMode == null) throw new IllegalArgumentException("halftoneMode == null");
        this.halftoneMode = halftoneMode;
        return this;
    }

    public FitMode getFitMode() { return fitMode; }
    public CaptPrintConfig setFitMode(FitMode fitMode) {
        if (fitMode == null) throw new IllegalArgumentException("fitMode == null");
        this.fitMode = fitMode;
        return this;
    }

    public int getCopies() { return copies; }
    public CaptPrintConfig setCopies(int copies) {
        this.copies = Math.max(1, Math.min(99, copies));
        return this;
    }

    public int getTonerDensity() { return tonerDensity; }
    public CaptPrintConfig setTonerDensity(int tonerDensity) {
        this.tonerDensity = Math.max(1, Math.min(5, tonerDensity));
        return this;
    }

    public boolean isTonerSave() { return tonerSave; }
    public CaptPrintConfig setTonerSave(boolean tonerSave) {
        this.tonerSave = tonerSave;
        return this;
    }

    public int getThresholdLuma() { return thresholdLuma; }
    public CaptPrintConfig setThresholdLuma(int thresholdLuma) {
        this.thresholdLuma = Math.max(1, Math.min(254, thresholdLuma));
        return this;
    }

    public int getLinesPerBand() { return linesPerBand; }
    public CaptPrintConfig setLinesPerBand(int linesPerBand) {
        this.linesPerBand = Math.max(16, Math.min(104, linesPerBand));
        return this;
    }
}
