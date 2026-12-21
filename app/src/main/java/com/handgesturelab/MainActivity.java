package com.handgesturelab;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Size;
import android.util.Range;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.view.Gravity;
import android.view.ViewGroup;
import android.graphics.Color;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Rebuild after restoring the previous silver-ring detection thresholds.
public class MainActivity extends AppCompatActivity {
    private static final int CAMERA_REQUEST = 7;
    private PreviewView previewView;
    private HandOverlay overlay;
    private TextView statusText, statsText;
    private HandLandmarker landmarker;
    private ExecutorService cameraExecutor;

    private long frameCount = 0L;
    private long detectedCount = 0L;
    private long lastStatsUpdate = 0L;
    private long totalInferenceMs = 0L;
    private long measuredInferenceFrames = 0L;
    private long cameraStartedAt = 0L;
    private boolean lastFound = false;
    private boolean lastRingFound = false;
    private boolean hasReportedDetectionState = false;
    private volatile boolean detectSilverRingForStatus = false;
    // Once a real ring is detected, keep the session unlocked even if it leaves the frame.
    private boolean ringUnlocked = false;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        cameraExecutor = Executors.newSingleThreadExecutor();
        buildScreen();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) startCamera();
        else ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(12, 16, 25));
        root.setPadding(16, 16, 16, 16);

        TextView heading = new TextView(this);
        heading.setText("HandGestureLab");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(24);
        heading.setGravity(Gravity.CENTER);
        root.addView(heading, new LinearLayout.LayoutParams(-1, 52));

        FrameHolder holder = new FrameHolder(this);
        previewView = new PreviewView(this);
        previewView.setScaleType(PreviewView.ScaleType.FIT_CENTER);
        holder.addView(previewView, new ViewGroup.LayoutParams(-1, -1));
        overlay = new HandOverlay(this);
        holder.addView(overlay, new ViewGroup.LayoutParams(-1, -1));
        LinearLayout.LayoutParams cameraParams = new LinearLayout.LayoutParams(-1, 0, 1f);
        cameraParams.topMargin = 12;
        cameraParams.bottomMargin = 12;
        root.addView(holder, cameraParams);

        statusText = new TextView(this);
        statusText.setText("در انتظار دوربین...");
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(18);
        statusText.setGravity(Gravity.CENTER);
        root.addView(statusText, new LinearLayout.LayoutParams(-1, 48));

        statsText = new TextView(this);
        statsText.setText("در حال اندازه‌گیری سرعت تشخیص...");
        statsText.setTextColor(0xFFB8C5D8);
        statsText.setTextSize(14);
        statsText.setGravity(Gravity.CENTER);
        root.addView(statsText, new LinearLayout.LayoutParams(-1, 42));

        TextView note = new TextView(this);
        note.setText("کف دست را روبه‌روی دوربین و کامل داخل کادر نگه دار.");
        note.setTextColor(0xFFB8C5D8);
        note.setTextSize(13);
        note.setGravity(Gravity.CENTER);
        root.addView(note, new LinearLayout.LayoutParams(-1, 42));
        setContentView(root);
    }

    private static class FrameHolder extends android.widget.FrameLayout {
        FrameHolder(android.content.Context c) { super(c); }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_REQUEST && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else statusText.setText("دسترسی دوربین داده نشد.");
    }

    private void startCamera() {
        try {
            BaseOptions base = BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build();
            HandLandmarker.HandLandmarkerOptions options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(base).setRunningMode(RunningMode.VIDEO).setNumHands(1).build();
            landmarker = HandLandmarker.createFromOptions(this, options);
        } catch (Exception e) {
            statusText.setText("مدل تشخیص بارگذاری نشد.");
            return;
        }

        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                Preview preview = new Preview.Builder()
                        .setTargetFrameRate(new Range<>(30, 60))
                        .build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setTargetResolution(new Size(480, 360))
                        .setTargetFrameRate(new Range<>(30, 60))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build();

                analysis.setAnalyzer(cameraExecutor, this::analyze);
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis);
                cameraStartedAt = SystemClock.elapsedRealtime();
                statusText.setText("دوربین فعال؛ دست را نشان بده.");
            } catch (Exception e) {
                statusText.setText("راه‌اندازی دوربین ناموفق بود.");
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void analyze(ImageProxy image) {
        Bitmap bitmap = null;
        try {
            int width = image.getWidth();
            int height = image.getHeight();
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            buffer.rewind();

            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(buffer);

            int rotation = image.getImageInfo().getRotationDegrees();
            if (rotation != 0) {
                Matrix matrix = new Matrix();
                matrix.postRotate(rotation);
                Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0, width, height, matrix, true);
                bitmap.recycle();
                bitmap = rotated;
            }

            MPImage mpImage = new BitmapImageBuilder(bitmap).build();
            long timestamp = SystemClock.elapsedRealtime();
            long inferenceStart = SystemClock.elapsedRealtime();
            HandLandmarkerResult result = landmarker.detectForVideo(mpImage, timestamp);
            long inferenceMs = SystemClock.elapsedRealtime() - inferenceStart;
            totalInferenceMs += inferenceMs;
            measuredInferenceFrames++;

            frameCount++;
            boolean found = !result.landmarks().isEmpty();
            if (found) detectedCount++;

            if (found) {
                float[] points = new float[42];
                for (int i = 0; i < 21; i++) {
                    points[i * 2] = result.landmarks().get(0).get(i).x();
                    points[i * 2 + 1] = result.landmarks().get(0).get(i).y();
                }
                if (!ringUnlocked && detectSilverRing(bitmap, result.landmarks().get(0))) {
                    ringUnlocked = true;
                }
                detectSilverRingForStatus = ringUnlocked;
                if (ringUnlocked) overlay.setPoints(points, bitmap.getWidth(), bitmap.getHeight());
                else overlay.clear();
            } else {
                // Do not relock when the hand or ring temporarily disappears.
                detectSilverRingForStatus = ringUnlocked;
                overlay.clear();
            }

            long now = SystemClock.elapsedRealtime();
            boolean ringFoundNow = detectSilverRingForStatus;
            boolean stateChanged = !hasReportedDetectionState || found != lastFound || ringFoundNow != lastRingFound;
            boolean updateStats = now - lastStatsUpdate >= 500L;

            if (stateChanged || updateStats) {
                final boolean detectedNow = found;
                final long totalNow = frameCount;
                final long detectedNowCount = detectedCount;
                final long averageInferenceMs = measuredInferenceFrames == 0 ? 0L : totalInferenceMs / measuredInferenceFrames;
                final long processedFps = measuredInferenceFrames * 1000L / Math.max(1L, now - cameraStartedAt);
                runOnUiThread(() -> {
                    if (stateChanged) {
                        statusText.setText(detectSilverRingForStatus
                                ? (detectedNow ? "انگشتر تأیید شد؛ تشخیص انگشت‌ها فعال است" : "انگشتر تأیید شد؛ دست را نشان بده")
                                : "انگشتر شناسایی نشد");
                    }
                    if (updateStats) {
                        statsText.setText("تشخیص: " + averageInferenceMs + " ms | سرعت: " + processedFps + " FPS"
                                + " | فریم دارای دست: " + detectedNowCount);
                    }
                });
                if (stateChanged) {
                    lastFound = found;
                    lastRingFound = ringFoundNow;
                    hasReportedDetectionState = true;
                }
                if (updateStats) lastStatsUpdate = now;
            }
        } catch (Exception e) {
            runOnUiThread(() -> statusText.setText("خطا در پردازش تصویر."));
        } finally {
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            image.close();
        }
    }


    // Detect a narrow reflective band on the ring finger, not just generally bright skin.
    private boolean detectSilverRing(Bitmap bitmap, java.util.List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> landmarks) {
        if (bitmap == null || landmarks == null || landmarks.size() < 18) return false;

        float x1 = landmarks.get(13).x() * bitmap.getWidth();
        float y1 = landmarks.get(13).y() * bitmap.getHeight();
        float x2 = landmarks.get(14).x() * bitmap.getWidth();
        float y2 = landmarks.get(14).y() * bitmap.getHeight();

        float dx = x2 - x1;
        float dy = y2 - y1;
        float length = (float) Math.sqrt(dx * dx + dy * dy);
        if (length < 16f) return false;

        float x17 = landmarks.get(17).x() * bitmap.getWidth();
        float y17 = landmarks.get(17).y() * bitmap.getHeight();
        float spacing = (float) Math.hypot(x1 - x17, y1 - y17);
        float fingerWidth = Math.max(7f, Math.min(spacing * 0.52f, length * 0.55f));

        float nx = -dy / length;
        float ny = dx / length;
        final int sections = 31;
        final int acrossSamples = 13;
        float[] lineBrightness = new float[sections];
        boolean[] brightMetalBand = new boolean[sections];

        for (int section = 0; section < sections; section++) {
            float t = 0.18f + section * 0.021f;
            float cx = x1 + dx * t;
            float cy = y1 + dy * t;
            int silverCount = 0;
            int silverBrightness = 0;
            int totalBrightness = 0;
            int valid = 0;

            for (int across = 0; across < acrossSamples; across++) {
                float side = (across - 6) / 6f;
                int px = Math.round(cx + nx * fingerWidth * 0.48f * side);
                int py = Math.round(cy + ny * fingerWidth * 0.48f * side);
                if (px < 0 || py < 0 || px >= bitmap.getWidth() || py >= bitmap.getHeight()) continue;

                int pixel = bitmap.getPixel(px, py);
                int red = android.graphics.Color.red(pixel);
                int green = android.graphics.Color.green(pixel);
                int blue = android.graphics.Color.blue(pixel);
                int max = Math.max(red, Math.max(green, blue));
                int min = Math.min(red, Math.min(green, blue));
                int brightness = (red + green + blue) / 3;

                totalBrightness += brightness;
                valid++;
                if (min >= 165 && max >= 185 && (max - min) <= 42) {
                    silverCount++;
                    silverBrightness += brightness;
                }
            }

            if (valid < 11) continue;
            lineBrightness[section] = totalBrightness / (float) valid;
            float averageSilver = silverCount == 0 ? 0f : silverBrightness / (float) silverCount;

            // Require a substantial neutral-silver strip across the finger.
            brightMetalBand[section] = silverCount >= 8 && averageSilver >= 185f;
        }

        // A real ring should form a narrow bright band with darker skin immediately beside it.
        int bestRun = 0;
        int run = 0;
        for (int i = 3; i < sections - 3; i++) {
            float adjacentBrightness = (lineBrightness[i - 3] + lineBrightness[i + 3]) * 0.5f;
            boolean hasLocalContrast = lineBrightness[i] >= adjacentBrightness + 12f;
            if (brightMetalBand[i] && hasLocalContrast) {
                run++;
                bestRun = Math.max(bestRun, run);
            } else {
                run = 0;
            }
        }
        return bestRun >= 2;
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (cameraExecutor != null) cameraExecutor.shutdown();
        if (landmarker != null) landmarker.close();
    }
}
