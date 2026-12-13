package io.cleanroom.lbp2900.capt;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;

import java.util.Arrays;

/**
 * Memory-safe 600-DPI band-by-band monochrome rasterizer and halftoning engine.
 *
 * <p>A full A4 page at 600 DPI is {@code 4736 x 6784} pixels (~128 MB if allocated as a single
 * {@code ARGB_8888} bitmap, which triggers OutOfMemoryError on Android). Instead, this engine
 * renders and halftones horizontal strips of {@code bandLines} height (e.g., {@code 4736 x 70}
 * = ~1.3 MB reusable buffer), carrying Floyd-Steinberg error-diffusion residuals seamlessly
 * across band boundaries.
 */
public final class MonochromeRasterizer {

    public interface BandConsumer {
        void onBand(int bandIndex, int startY, int lineCount, byte[] packedMonoBand) throws Exception;
    }

    // 8x8 Bayer threshold matrix normalized to [0..255]
    private static final int[] BAYER_8X8 = {
          2, 130,  34, 162,  10, 138,  42, 170,
        194,  66, 226,  98, 202,  74, 234, 106,
         50, 178,  18, 146,  58, 186,  26, 154,
        242, 114, 210,  82, 250, 122, 218,  90,
         14, 142,  46, 174,   6, 134,  38, 166,
        206,  78, 238, 110, 198,  70, 230, 102,
         62, 190,  30, 158,  54, 182,  22, 150,
        254, 126, 222,  94, 246, 118, 214,  86
    };

    private MonochromeRasterizer() {}

    /**
     * Streams a source {@link Bitmap} onto the target {@link CaptPaperSize} at 600 DPI,
     * emitting packed 1-bit monochrome bands ({@code 1} = black toner dot, {@code 0} = white)
     * to {@code consumer}.
     */
    public static void rasterizeBitmapInBands(Bitmap source, CaptPrintConfig config, BandConsumer consumer)
            throws Exception {
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
            throw new IllegalArgumentException("Source bitmap must have non-zero dimensions");
        }
        CaptPaperSize paper = config.getPaperSize();
        final int pageW = paper.getPrintableWidthPx();
        final int pageH = paper.getPrintableHeightPx();
        final int bytesPerLine = paper.getBytesPerLine();
        final int bandLines = config.getLinesPerBand();

        // Compute scale & placement on 600-DPI printable canvas
        float scaleX = (float) pageW / (float) source.getWidth();
        float scaleY = (float) pageH / (float) source.getHeight();
        float scale = (config.getFitMode() == CaptPrintConfig.FitMode.FIT_WIDTH)
                ? scaleX
                : Math.min(scaleX, scaleY);

        float scaledW = source.getWidth() * scale;
        float scaledH = source.getHeight() * scale;
        float offsetX = (pageW - scaledW) * 0.5f;
        float offsetY = (config.getFitMode() == CaptPrintConfig.FitMode.FIT_WIDTH)
                ? 0f
                : Math.max(0f, (pageH - scaledH) * 0.5f);

        Bitmap stripBitmap = Bitmap.createBitmap(pageW, bandLines, Bitmap.Config.ARGB_8888);
        Canvas stripCanvas = new Canvas(stripBitmap);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        paint.setFilterBitmap(true);
        Matrix matrix = new Matrix();

        int[] argbPixels = new int[pageW * bandLines];
        byte[] monoOut = new byte[bytesPerLine * bandLines];

        // Persistent error buffers across bands so Floyd-Steinberg has zero seam artifacts
        int[] errCurr = new int[pageW + 2];
        int[] errNext = new int[pageW + 2];

        try {
            int bandIndex = 0;
            for (int y = 0; y < pageH; y += bandLines) {
                int lines = Math.min(bandLines, pageH - y);
                stripBitmap.eraseColor(Color.WHITE);

                matrix.reset();
                matrix.postScale(scale, scale);
                matrix.postTranslate(offsetX, offsetY - y);
                stripCanvas.drawBitmap(source, matrix, paint);

                stripBitmap.getPixels(argbPixels, 0, pageW, 0, 0, pageW, lines);
                Arrays.fill(monoOut, 0, bytesPerLine * lines, (byte) 0);

                halftoneStrip(
                        argbPixels, pageW, lines, y,
                        config.getHalftoneMode(), config.getThresholdLuma(), config.isTonerSave(),
                        errCurr, errNext, monoOut, bytesPerLine
                );

                byte[] slice = (lines == bandLines)
                        ? monoOut
                        : Arrays.copyOf(monoOut, bytesPerLine * lines);
                consumer.onBand(bandIndex++, y, lines, slice);
            }
        } finally {
            stripBitmap.recycle();
        }
    }

    /**
     * Pure-array halftoning routine (usable directly in JVM unit tests without Android Canvas).
     * Converts {@code width x lines} ARGB pixels into packed 1-bit monochrome bytes
     * ({@code 1} = black toner, {@code 0} = white paper).
     */
    public static void halftoneStrip(int[] argb, int width, int lines, int globalStartY,
                                     CaptPrintConfig.HalftoneMode mode, int threshold, boolean tonerSave,
                                     int[] errCurr, int[] errNext,
                                     byte[] monoOut, int bytesPerLine) {
        for (int row = 0; row < lines; row++) {
            int rowPixelOffset = row * width;
            int rowByteOffset = row * bytesPerLine;
            int globalY = globalStartY + row;

            if (mode == CaptPrintConfig.HalftoneMode.FLOYD_STEINBERG) {
                System.arraycopy(errNext, 0, errCurr, 0, width + 2);
                Arrays.fill(errNext, 0);
            }

            for (int x = 0; x < width; x++) {
                if (tonerSave && (((x + globalY) & 3) == 0)) {
                    // 25% micro-screen dot skip in Toner Save mode
                    continue;
                }

                int px = argb[rowPixelOffset + x];
                int a = (px >>> 24) & 0xFF;
                int luma;
                if (a == 0) {
                    luma = 255; // transparent -> white paper
                } else {
                    int r = (px >>> 16) & 0xFF;
                    int g = (px >>> 8) & 0xFF;
                    int b = px & 0xFF;
                    // ITU-R BT.601 integer luminance: (77*R + 150*G + 29*B) >> 8
                    luma = (77 * r + 150 * g + 29 * b) >> 8;
                    if (a < 255) {
                        luma = ((luma * a) + 255 * (255 - a)) / 255;
                    }
                }

                boolean blackDot;
                switch (mode) {
                    case ADAPTIVE_THRESHOLD:
                        blackDot = luma < threshold;
                        break;

                    case BAYER_8X8:
                        int bayer = BAYER_8X8[((globalY & 7) << 3) | (x & 7)];
                        blackDot = luma < bayer;
                        break;

                    case FLOYD_STEINBERG:
                    default:
                        int adjusted = luma + (errCurr[x + 1] >> 4);
                        if (adjusted < 0) adjusted = 0;
                        else if (adjusted > 255) adjusted = 255;
                        blackDot = adjusted < 128;
                        int target = blackDot ? 0 : 255;
                        int err = adjusted - target;
                        errCurr[x + 2] += err * 7;
                        errNext[x]     += err * 3;
                        errNext[x + 1] += err * 5;
                        errNext[x + 2] += err;
                        break;
                }

                if (blackDot) {
                    monoOut[rowByteOffset + (x >> 3)] |= (byte) (0x80 >>> (x & 7));
                }
            }
        }
    }
}
