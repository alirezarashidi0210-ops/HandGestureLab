package com.handgesturelab;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Size;
import android.widget.TextView;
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
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    private static final int CAMERA_REQUEST = 7;
    private PreviewView previewView;
    private HandOverlay overlay;
    private TextView statusText;
    private HandLandmarker landmarker;
    private ExecutorService cameraExecutor;
    // Reuse one camera-frame bitmap instead of allocating and recycling it on every frame.
    private Bitmap reusableBitmap;
    private volatile boolean scanStarted = false;
    private int thumbsUpStableFrames = 0;
    private static final int THUMBS_UP_STABLE_FRAMES = 5;
    private int cachedRotationDegrees = -1;
    private ImageProcessingOptions cachedImageOptions;

    private boolean keepScreenAwake = false;
    private boolean fistsArmed = false;
    private boolean rectangleVisible = false;
    private int fistStableFrames = 0;
    private int openStableFrames = 0;
    private static final int GESTURE_STABLE_FRAMES = 6;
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
        holder.setBackgroundColor(Color.BLACK);

        // Keep the actual camera viewport at portrait 3:4, centered on screen.
        AspectFrame cameraFrame = new AspectFrame(this);
        cameraFrame.setBackgroundColor(Color.BLACK);
        android.widget.FrameLayout.LayoutParams cameraFrameParams =
                new android.widget.FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        holder.addView(cameraFrame, cameraFrameParams);

        previewView = new PreviewView(this);
        previewView.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        cameraFrame.addView(previewView, new ViewGroup.LayoutParams(-1, -1));

        overlay = new HandOverlay(this);
        cameraFrame.addView(overlay, new ViewGroup.LayoutParams(-1, -1));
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

    // Measures the camera viewport to an exact portrait 3:4 ratio and centers it.
    private static class AspectFrame extends android.widget.FrameLayout {
        AspectFrame(android.content.Context c) { super(c); }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int availableWidth = MeasureSpec.getSize(widthMeasureSpec);
            int availableHeight = MeasureSpec.getSize(heightMeasureSpec);
            int width = Math.min(availableWidth, availableHeight * 3 / 4);
            int height = width * 4 / 3;
            if (height > availableHeight) {
                height = availableHeight;
                width = height * 3 / 4;
            }
            int exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
            int exactHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
            super.onMeasure(exactWidth, exactHeight);
            setMeasuredDimension(width, height);
        }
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
                        .setNumHands(2)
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
                        .setNumHands(2)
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
                // Preview use case is created in bindSelectedCamera() so the front
                // camera can request a higher preview resolution without changing analysis.
                cameraPreview = null;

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
        if (cameraProvider == null || cameraAnalysis == null) return;
        cameraProvider.unbindAll();

        CameraSelector selector = frontCamera
                ? CameraSelector.DEFAULT_FRONT_CAMERA
                : CameraSelector.DEFAULT_BACK_CAMERA;

        // Request a higher 4:3 preview stream from the selfie camera.
        // Keep the analysis stream at 640x480 to preserve hand-tracking speed.
        Size previewSize = frontCamera
                ? new Size(1280, 960)
                : new Size(640, 480);

        cameraPreview = new Preview.Builder()
                .setTargetResolution(previewSize)
                .build();
        cameraPreview.setSurfaceProvider(previewView.getSurfaceProvider());

        cameraProvider.bindToLifecycle(this, selector, cameraPreview, cameraAnalysis);
        overlay.clear();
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
        try {
            int width = image.getWidth();
            int height = image.getHeight();
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            buffer.rewind();

            // Reuse the same pixel buffer between frames; recreate it only if camera dimensions change.
            if (reusableBitmap == null || reusableBitmap.isRecycled()
                    || reusableBitmap.getWidth() != width || reusableBitmap.getHeight() != height) {
                if (reusableBitmap != null && !reusableBitmap.isRecycled()) reusableBitmap.recycle();
                reusableBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            }
            reusableBitmap.copyPixelsFromBuffer(buffer);

            // Let MediaPipe handle rotation internally, avoiding a second full-frame bitmap copy.
            int rotation = image.getImageInfo().getRotationDegrees();
            if (cachedImageOptions == null || cachedRotationDegrees != rotation) {
                cachedImageOptions = ImageProcessingOptions.builder()
                        .setRotationDegrees(rotation)
                        .build();
                cachedRotationDegrees = rotation;
            }

            MPImage mpImage = new BitmapImageBuilder(reusableBitmap).build();
            long timestamp = SystemClock.elapsedRealtime();
            HandLandmarkerResult result = landmarker.detectForVideo(mpImage, cachedImageOptions, timestamp);
            int processedWidth = (rotation == 90 || rotation == 270) ? height : width;
            int processedHeight = (rotation == 90 || rotation == 270) ? width : height;
            List<List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>> detectedHands =
                    result.landmarks();

            // Start scanning after a stable thumbs-up gesture.
            if (!scanStarted) {
                boolean thumbsUpFound = false;
                for (List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> hand
                        : detectedHands) {
                    if (isThumbsUp(hand)) {
                        thumbsUpFound = true;
                        break;
                    }
                }
                thumbsUpStableFrames = thumbsUpFound ? thumbsUpStableFrames + 1 : 0;
                if (thumbsUpStableFrames < THUMBS_UP_STABLE_FRAMES) {
                    runOnUiThread(() -> statusText.setText("برای شروع اسکن، علامت لایک را نشان بده."));
                    overlay.clear();
                    return;
                }
                scanStarted = true;
                fistsArmed = false;
                fistStableFrames = 0;
                openStableFrames = 0;
                rectangleVisible = false;
                runOnUiThread(() -> statusText.setText("اسکن شروع شد."));
            }

            boolean found = detectedHands.size() >= 2;

            if (!detectedHands.isEmpty()) {
                ArrayList<List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>> hands =
                        new ArrayList<>(detectedHands);
                Collections.sort(hands, (left, right) -> {
                    float lx = (mappedX(left.get(4), rotation) + mappedX(left.get(8), rotation)) * 0.5f;
                    float rx = (mappedX(right.get(4), rotation) + mappedX(right.get(8), rotation)) * 0.5f;
                    if (frontCamera) { lx = 1f - lx; rx = 1f - rx; }
                    return Float.compare(lx, rx);
                });

                int visibleHands = Math.min(2, hands.size());
                float[] points = new float[visibleHands * 42];
                for (int h = 0; h < visibleHands; h++) {
                    List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm = hands.get(h);
                    for (int i = 0; i < 21; i++) {
                        float x = mappedX(lm.get(i), rotation);
                        float y = mappedY(lm.get(i), rotation);
                        points[h * 42 + i * 2] = frontCamera ? 1f - x : x;
                        points[h * 42 + i * 2 + 1] = y;
                    }
                }

                if (found) {
                    boolean bothFists = isFist(hands.get(0)) && isFist(hands.get(1));
                    boolean bothOpen = isOpenHand(hands.get(0)) && isOpenHand(hands.get(1));

                    // Rectangle gesture remains exclusive to two detected hands.
                    if (bothFists) {
                        fistStableFrames++;
                        openStableFrames = 0;
                        if (fistStableFrames >= GESTURE_STABLE_FRAMES) {
                            fistsArmed = true;
                        }
                    } else {
                        fistStableFrames = 0;
                        if (fistsArmed && bothOpen) {
                            openStableFrames++;
                            if (openStableFrames >= GESTURE_STABLE_FRAMES) {
                                rectangleVisible = !rectangleVisible;
                                fistsArmed = false;
                                openStableFrames = 0;
                            }
                        } else {
                            openStableFrames = 0;
                        }
                    }
                } else {
                    fistsArmed = false;
                    fistStableFrames = 0;
                    openStableFrames = 0;
                    rectangleVisible = false;
                }

                overlay.setPoints(points, processedWidth, processedHeight, rectangleVisible);
            } else {
                fistsArmed = false;
                fistStableFrames = 0;
                openStableFrames = 0;
                overlay.clear();
            }
        } catch (Exception e) {
            runOnUiThread(() -> statusText.setText("خطا در پردازش تصویر."));
        } finally {
            image.close();
        }
    }


    // A thumbs-up is recognized when the thumb is extended and all four
    // other fingers are folded. The gesture must remain stable for five frames.
    private boolean isThumbsUp(
            List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm) {
        if (lm == null || lm.size() < 21) return false;

        int[][] fingers = {{8, 6}, {12, 10}, {16, 14}, {20, 18}};
        for (int[] finger : fingers) {
            if (distance(lm, 0, finger[0]) >= distance(lm, 0, finger[1]) * 0.98f) {
                return false;
            }
        }

        return distance(lm, 4, 0) > distance(lm, 3, 0) * 1.18f
                && distance(lm, 4, 5) > distance(lm, 3, 5) * 1.10f;
    }

    // Convert MediaPipe's camera-buffer coordinates into the rotated portrait preview.
    private float mappedX(com.google.mediapipe.tasks.components.containers.NormalizedLandmark lm,
                          int rotation) {
        if (rotation == 90) return 1f - lm.y();
        if (rotation == 180) return 1f - lm.x();
        if (rotation == 270) return lm.y();
        return lm.x();
    }

    private float mappedY(com.google.mediapipe.tasks.components.containers.NormalizedLandmark lm,
                          int rotation) {
        if (rotation == 90) return lm.x();
        if (rotation == 180) return 1f - lm.y();
        if (rotation == 270) return 1f - lm.x();
        return lm.y();
    }

    // Toggle the rectangle only after the two-hand fist -> open-hand sequence.
    private boolean isFist(
            List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm) {
        if (lm == null || lm.size() < 21) return false;
        int[][] fingers = {{8, 6}, {12, 10}, {16, 14}, {20, 18}};
        // A fist is valid only when ALL four fingers are folded, not merely three.
        for (int[] finger : fingers) {
            if (distance(lm, 0, finger[0]) >= distance(lm, 0, finger[1]) * 0.98f) {
                return false;
            }
        }
        // The thumb must also fold inward toward the palm.
        boolean thumbFolded = distance(lm, 4, 5) < distance(lm, 3, 5) * 1.18f
                && distance(lm, 4, 0) < distance(lm, 3, 0) * 1.12f;
        return thumbFolded;
    }

    private boolean isOpenHand(
            List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm) {
        if (lm == null || lm.size() < 21) return false;
        int[][] fingers = {{8, 6}, {12, 10}, {16, 14}, {20, 18}};
        // Require all four fingers to be extended before completing the gesture.
        for (int[] finger : fingers) {
            if (distance(lm, 0, finger[0]) <= distance(lm, 0, finger[1]) * 1.10f) {
                return false;
            }
        }
        return distance(lm, 4, 0) > distance(lm, 3, 0) * 1.05f;
    }

    private float distance(
            List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm,
            int a, int b) {
        float dx = lm.get(a).x() - lm.get(b).x();
        float dy = lm.get(a).y() - lm.get(b).y();
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (cameraExecutor != null) cameraExecutor.shutdown();
        if (landmarker != null) landmarker.close();
        if (reusableBitmap != null && !reusableBitmap.isRecycled()) {
            reusableBitmap.recycle();
            reusableBitmap = null;
        }
    }
}
