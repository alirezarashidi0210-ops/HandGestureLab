package com.handgesturelab;

import android.graphics.Bitmap;

/**
 * Lightweight luminance CLAHE for the analysis frame only.
 * The camera PreviewView is a separate CameraX stream and remains untouched.
 */
final class ClaheFilter {
    private static final int TILES_X = 8;
    private static final int TILES_Y = 6;
    private static final float CLIP_LIMIT = 2.0f;
    // The analyzer is single-threaded, so these work buffers can safely be reused each frame.
    private static final int[][][] LUT = new int[TILES_Y][TILES_X][256];
    private static final int[] HISTOGRAM = new int[256];

    private ClaheFilter() { }

    static void apply(Bitmap bitmap, int[] pixels) {
        final int width = bitmap.getWidth();
        final int height = bitmap.getHeight();
        final int required = width * height;
        if (pixels == null || pixels.length < required) {
            throw new IllegalArgumentException("Pixel buffer is too small");
        }

        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);

        int[][][] lut = LUT;
        int[] hist = HISTOGRAM;
        for (int ty = 0; ty < TILES_Y; ty++) {
            int top = ty * height / TILES_Y;
            int bottom = (ty + 1) * height / TILES_Y;
            for (int tx = 0; tx < TILES_X; tx++) {
                int left = tx * width / TILES_X;
                int right = (tx + 1) * width / TILES_X;
                java.util.Arrays.fill(hist, 0);
                int tilePixels = (right - left) * (bottom - top);

                for (int y = top; y < bottom; y++) {
                    int row = y * width;
                    for (int x = left; x < right; x++) {
                        int color = pixels[row + x];
                        int r = (color >>> 16) & 255;
                        int g = (color >>> 8) & 255;
                        int b = color & 255;
                        int luminance = (77 * r + 150 * g + 29 * b) >>> 8;
                        hist[luminance]++;
                    }
                }

                int clip = Math.max(1, (int) (CLIP_LIMIT * tilePixels / 256f));
                int excess = 0;
                for (int i = 0; i < 256; i++) {
                    if (hist[i] > clip) {
                        excess += hist[i] - clip;
                        hist[i] = clip;
                    }
                }
                int each = excess / 256;
                int remainder = excess - each * 256;
                for (int i = 0; i < 256; i++) hist[i] += each;
                // Spread the remainder evenly instead of creating a strong low-end bias.
                if (remainder > 0) {
                    int step = Math.max(1, 256 / remainder);
                    for (int i = 0, added = 0; i < 256 && added < remainder; i += step, added++) {
                        hist[i]++;
                    }
                }

                int cumulative = 0;
                int cdfMin = -1;
                for (int i = 0; i < 256; i++) {
                    cumulative += hist[i];
                    if (cdfMin < 0 && cumulative > 0) cdfMin = cumulative;
                    int mapped = tilePixels > cdfMin
                            ? Math.round((cumulative - cdfMin) * 255f / (tilePixels - cdfMin))
                            : i;
                    lut[ty][tx][i] = Math.max(0, Math.min(255, mapped));
                }
            }
        }

        // Interpolate between neighboring tile maps to avoid visible tile boundaries.
        for (int y = 0; y < height; y++) {
            float gy = (y + 0.5f) * TILES_Y / height - 0.5f;
            int y0 = (int) Math.floor(gy);
            float fy = gy - y0;
            if (y0 < 0) { y0 = 0; fy = 0f; }
            int y1 = Math.min(TILES_Y - 1, y0 + 1);
            if (y0 >= TILES_Y - 1) { y0 = TILES_Y - 1; y1 = y0; fy = 0f; }

            int row = y * width;
            for (int x = 0; x < width; x++) {
                float gx = (x + 0.5f) * TILES_X / width - 0.5f;
                int x0 = (int) Math.floor(gx);
                float fx = gx - x0;
                if (x0 < 0) { x0 = 0; fx = 0f; }
                int x1 = Math.min(TILES_X - 1, x0 + 1);
                if (x0 >= TILES_X - 1) { x0 = TILES_X - 1; x1 = x0; fx = 0f; }

                int index = row + x;
                int color = pixels[index];
                int a = (color >>> 24) & 255;
                int r = (color >>> 16) & 255;
                int g = (color >>> 8) & 255;
                int b = color & 255;
                int oldY = (77 * r + 150 * g + 29 * b) >>> 8;

                float topLeft = lut[y0][x0][oldY];
                float topRight = lut[y0][x1][oldY];
                float bottomLeft = lut[y1][x0][oldY];
                float bottomRight = lut[y1][x1][oldY];
                float topValue = topLeft + (topRight - topLeft) * fx;
                float bottomValue = bottomLeft + (bottomRight - bottomLeft) * fx;
                int newY = Math.max(0, Math.min(255,
                        Math.round(topValue + (bottomValue - topValue) * fy)));

                float scale = oldY > 0 ? newY / (float) oldY : 1f;
                int nr = Math.max(0, Math.min(255, Math.round(r * scale)));
                int ng = Math.max(0, Math.min(255, Math.round(g * scale)));
                int nb = Math.max(0, Math.min(255, Math.round(b * scale)));
                pixels[index] = (a << 24) | (nr << 16) | (ng << 8) | nb;
            }
        }

        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
    }
}
