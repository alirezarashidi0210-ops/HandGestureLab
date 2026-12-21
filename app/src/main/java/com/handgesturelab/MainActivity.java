package com.handgesturelab;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Size;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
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
import com.google.mediapipe.tasks.core.Delegate;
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
    private TextView statusText;
    private HandLandmarker landmarker;
    private ExecutorService cameraExecutor;

    private boolean lastFound = false;
    private boolean lastRingFound = false;
    private boolean hasReportedDetectionState = false;
    private volatile boolean detectSilverRingForStatus = false;
    // Once a real ring is detected, keep the session unlocked even if it leaves the frame.
    private boolean ringUnlocked = false;
    private boolean keepScreenAwake = false;
    private boolean penWasDrawing = false;
    private volatile boolean frontCamera = false;
    private ProcessCameraProvider cameraProvider;
    private Preview cameraPreview;
    private ImageAnalysis cameraAnalysis;
    private GestureDetector swipeDetector;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        cameraExecutor = Executors.newSingleThreadExecutor();
        buildScreen();
        askKeepScreenAwakeOnce();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) startCamera();
        else ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
    }

    private void buildScreen() {
        // Keep status updates available internally, but show no text over or below the camera.
        statusText = new TextView(this);

        FrameHolder holder = new FrameHolder(this);
        previewView = new PreviewView(this);
        previewView.setScaleType(PreviewView.ScaleType.FIT_CENTER);
        holder.addView(previewView, new ViewGroup.LayoutParams(-1, -1));

        overlay = new HandOverlay(this);
        holder.addView(overlay, new ViewGroup.LayoutParams(-1, -1));
        swipeDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onFling(MotionEvent start, MotionEvent end, float velocityX, float velocityY) {
                float dx = end.getX() - start.getX();
                float dy = end.getY() - start.getY();
                if (Math.abs(dy) > dp(70) && Math.abs(dy) > Math.abs(dx) * 1.25f) {
                    switchCamera();
                    return true;
                }
                return false;
            }
        });
        overlay.setOnTouchListener((view, event) -> {
            swipeDetector.onTouchEvent(event);
            return true;
        });

        keepScreenAwake = getPreferences(MODE_PRIVATE).getBoolean("keep_screen_awake", false);
        if (keepScreenAwake) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        setContentView(holder);
        getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }


    private void askKeepScreenAwakeOnce() {
        android.content.SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        if (prefs.contains("keep_screen_awake")) return;

        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("روشن ماندن صفحه")
                .setMessage("می‌خواهی هنگام استفاده از برنامه، صفحه گوشی خاموش نشود؟")
                .setPositiveButton("بله", (dialog, which) -> {
                    prefs.edit().putBoolean("keep_screen_awake", true).apply();
                    keepScreenAwake = true;
                    getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                })
                .setNegativeButton("خیر", (dialog, which) -> {
                    prefs.edit().putBoolean("keep_screen_awake", false).apply();
                    keepScreenAwake = false;
                    getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                })
                .setOnCancelListener(dialog ->
                        prefs.edit().putBoolean("keep_screen_awake", false).apply())
                .show();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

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
            // Try GPU acceleration first; fall back to CPU if this device/runtime cannot initialize it.
            // Trigger build after correcting the MediaPipe delegate import.
            // Build trigger for the GPU delegate test.
            try {
                BaseOptions gpuBase = BaseOptions.builder()
                        .setModelAssetPath("hand_landmarker.task")
                        .setDelegate(Delegate.GPU)
                        .build();
                HandLandmarker.HandLandmarkerOptions gpuOptions = HandLandmarker.HandLandmarkerOptions.builder()
                        .setBaseOptions(gpuBase)
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumHands(1)
                        .build();
                landmarker = HandLandmarker.createFromOptions(this, gpuOptions);
            } catch (Exception gpuError) {
                BaseOptions cpuBase = BaseOptions.builder()
                        .setModelAssetPath("hand_landmarker.task")
                        .setDelegate(Delegate.CPU)
                        .build();
                HandLandmarker.HandLandmarkerOptions cpuOptions = HandLandmarker.HandLandmarkerOptions.builder()
                        .setBaseOptions(cpuBase)
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumHands(1)
                        .build();
                landmarker = HandLandmarker.createFromOptions(this, cpuOptions);
            }
        } catch (Exception e) {
            statusText.setText("مدل تشخیص بارگذاری نشد.");
            return;
        }

        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                cameraProvider = provider;
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());
                cameraPreview = preview;

                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setTargetResolution(new Size(640, 480))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build();

                analysis.setAnalyzer(cameraExecutor, this::analyze);
                cameraAnalysis = analysis;
                bindSelectedCamera();
                statusText.setText("دوربین فعال؛ دست را نشان بده.");
            } catch (Exception e) {
                statusText.setText("راه‌اندازی دوربین ناموفق بود.");
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindSelectedCamera() {
        if (cameraProvider == null || cameraPreview == null || cameraAnalysis == null) return;
        cameraProvider.unbindAll();
        CameraSelector selector = frontCamera
                ? CameraSelector.DEFAULT_FRONT_CAMERA
                : CameraSelector.DEFAULT_BACK_CAMERA;
        cameraProvider.bindToLifecycle(this, selector, cameraPreview, cameraAnalysis);
        overlay.clear();
        penWasDrawing = false;
    }

    private void switchCamera() {
        if (cameraProvider == null) return;
        frontCamera = !frontCamera;
        try {
            bindSelectedCamera();
        } catch (Exception e) {
            frontCamera = !frontCamera;
            try { bindSelectedCamera(); } catch (Exception ignored) { }
        }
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
            HandLandmarkerResult result = landmarker.detectForVideo(mpImage, timestamp);
            boolean found = !result.landmarks().isEmpty();

            if (found) {
                float[] points = new float[42];
                for (int i = 0; i < 21; i++) {
                    points[i * 2] = frontCamera ? 1f - result.landmarks().get(0).get(i).x() : result.landmarks().get(0).get(i).x();
                    points[i * 2 + 1] = result.landmarks().get(0).get(i).y();
                }
                if (!ringUnlocked && detectSilverRing(bitmap, result.landmarks().get(0))) {
                    ringUnlocked = true;
                }
                detectSilverRingForStatus = ringUnlocked;
                if (ringUnlocked) {
                    overlay.setPoints(points, bitmap.getWidth(), bitmap.getHeight());
                    handlePenGesture(result.landmarks().get(0), bitmap.getWidth(), bitmap.getHeight(), frontCamera);
                } else {
                    penWasDrawing = false;
                    overlay.clear();
                }
            } else {
                // Do not relock when the hand or ring temporarily disappears.
                detectSilverRingForStatus = ringUnlocked;
                penWasDrawing = false;
                overlay.clear();
            }

            boolean ringFoundNow = detectSilverRingForStatus;
            boolean stateChanged = !hasReportedDetectionState || found != lastFound || ringFoundNow != lastRingFound;

            if (stateChanged) {
                final boolean detectedNow = found;
                runOnUiThread(() -> statusText.setText(detectSilverRingForStatus
                        ? (detectedNow ? "انگشتر تأیید شد؛ تشخیص انگشت‌ها فعال است" : "انگشتر تأیید شد؛ دست را نشان بده")
                        : "انگشتر شناسایی نشد"));
                lastFound = found;
                lastRingFound = ringFoundNow;
                hasReportedDetectionState = true;
            }
        } catch (Exception e) {
            runOnUiThread(() -> statusText.setText("خطا در پردازش تصویر."));
        } finally {
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            image.close();
        }
    }


    // Start with a thumb/index pinch; keep drawing despite movement of the other fingers.
    // Fully separating thumb and index clears the whole canvas.
    private void handlePenGesture(
            java.util.List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm,
            int imageWidth, int imageHeight, boolean mirrorX) {
        if (lm == null || lm.size() < 21) return;

        float palmScale = distance(lm, 0, 9);
        if (palmScale < 0.001f) return;

        float pinchRatio = distance(lm, 4, 8) / palmScale;
        // Three raised fingers are required only to START drawing.
        // Once drawing has started, lowering them must not interrupt the stroke.
        boolean threeFingersUp =
                distance(lm, 0, 12) > distance(lm, 0, 10) * 1.12f &&
                distance(lm, 0, 16) > distance(lm, 0, 14) * 1.12f &&
                distance(lm, 0, 20) > distance(lm, 0, 18) * 1.12f;

        // Keep a dead zone between pinch and full release to prevent flicker.
        boolean pinched = pinchRatio < 0.34f;
        boolean fullySeparated = pinchRatio > 0.78f;

        if ((pinched && threeFingersUp) || (penWasDrawing && !fullySeparated)) {
            float x = lm.get(8).x();
            float y = lm.get(8).y();
            if (mirrorX) x = 1f - x;
            overlay.addPenPoint(x, y, imageWidth, imageHeight, !penWasDrawing);
            penWasDrawing = true;
        } else if (penWasDrawing && fullySeparated) {
            overlay.clearInk();
            penWasDrawing = false;
        }
    }

    private float distance(
            java.util.List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm,
            int a, int b) {
        float dx = lm.get(a).x() - lm.get(b).x();
        float dy = lm.get(a).y() - lm.get(b).y();
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    // Detect the ring finger's gray metallic band using neutral color and a local band pattern,
    // not a bright specular reflection.
    private boolean detectSilverRing(Bitmap bitmap, java.util.List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> landmarks) {
        if (bitmap == null || landmarks == null || landmarks.size() < 18) return false;

        float x1 = landmarks.get(13).x() * bitmap.getWidth();
        float y1 = landmarks.get(13).y() * bitmap.getHeight();
        float x2 = landmarks.get(14).x() * bitmap.getWidth();
        float y2 = landmarks.get(14).y() * bitmap.getHeight();

        float dx = x2 - x1;
        float dy = y2 - y1;
        float length = (float) Math.hypot(dx, dy);
        if (length < 16f) return false;

        float x17 = landmarks.get(17).x() * bitmap.getWidth();
        float y17 = landmarks.get(17).y() * bitmap.getHeight();
        float spacing = (float) Math.hypot(x1 - x17, y1 - y17);
        float fingerWidth = Math.max(7f, Math.min(spacing * 0.52f, length * 0.55f));

        float nx = -dy / length;
        float ny = dx / length;
        final int sections = 31;
        final int acrossSamples = 13;
        float[] metalCoverage = new float[sections];

        for (int section = 0; section < sections; section++) {
            // Search the proximal part of the ring finger, where a ring normally sits.
            float t = 0.16f + section * 0.022f;
            float cx = x1 + dx * t;
            float cy = y1 + dy * t;
            int metalCount = 0;
            int valid = 0;

            for (int across = 0; across < acrossSamples; across++) {
                float side = (across - 6) / 6f;
                int px = Math.round(cx + nx * fingerWidth * 0.46f * side);
                int py = Math.round(cy + ny * fingerWidth * 0.46f * side);
                if (px < 0 || py < 0 || px >= bitmap.getWidth() || py >= bitmap.getHeight()) continue;

                int pixel = bitmap.getPixel(px, py);
                int red = android.graphics.Color.red(pixel);
                int green = android.graphics.Color.green(pixel);
                int blue = android.graphics.Color.blue(pixel);
                int max = Math.max(red, Math.max(green, blue));
                int min = Math.min(red, Math.min(green, blue));
                int brightness = (red + green + blue) / 3;

                valid++;
                // Gray/silver metal can be dark or moderately bright; ignore white glare.
                if (brightness >= 48 && brightness <= 205 && (max - min) <= 48) {
                    metalCount++;
                }
            }

            if (valid < 10) continue;
            metalCoverage[section] = metalCount / (float) valid;
        }

        // A ring should create a compact cross-finger strip of neutral gray pixels,
        // with noticeably less gray coverage immediately before and after the strip.
        int bestRun = 0;
        int run = 0;
        for (int i = 3; i < sections - 3; i++) {
            float adjacent = (metalCoverage[i - 3] + metalCoverage[i + 3]) * 0.5f;
            boolean metalBand = metalCoverage[i] >= 0.52f
                    && metalCoverage[i] >= adjacent + 0.18f;
            if (metalBand) {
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
